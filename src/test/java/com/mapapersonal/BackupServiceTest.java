package com.mapapersonal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mapapersonal.model.*;
import com.mapapersonal.repository.UserRepository;
import com.mapapersonal.service.AtlasService;
import com.mapapersonal.service.impl.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static com.mapapersonal.web.ApiModels.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:backupTests;DB_CLOSE_DELAY=-1", "admin.email=backup-admin@example.test", "admin.initial-password=synthetic-password-123"})
@AutoConfigureMockMvc
class BackupServiceTest {
    @Autowired BackupService backups;
    @Autowired AtlasService atlas;
    @Autowired ListService lists;
    @Autowired PresenceService presence;
    @Autowired UserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;

    String account() {
        AppUser user = new AppUser(); user.email = UUID.randomUUID() + "@example.test"; user.displayName = "QA";
        user.passwordHash = encoder.encode("synthetic-password-123"); users.saveAndFlush(user); return user.email;
    }
    Long place(String email, String name) {
        return atlas.savePlace(email, null, new PlaceInput(name, Place.Category.CAFE, "QA", 42.88, -8.54, Place.Status.WANT_TO_GO, "private", true, false)).id();
    }
    @Test void adminRoleIsOnlyConfiguredAccountAndNormalAccountsCannotExport() throws Exception {
        mvc.perform(get("/api/admin/backup").with(user(account()))).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/register").with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new Register("backup-admin@example.test", "synthetic-password-123", "Pretend admin")))).andExpect(status().isConflict());
        var login = mvc.perform(post("/api/auth/login").with(csrf()).param("email", "backup-admin@example.test").param("password", "synthetic-password-123"))
            .andExpect(status().isNoContent()).andReturn();
        mvc.perform(get("/api/auth/me").session((org.springframework.mock.web.MockHttpSession) login.getRequest().getSession(false)))
            .andExpect(jsonPath("$.admin").value(true)).andExpect(jsonPath("$.passwordHash").doesNotExist());
    }
    @Test void backupRoundTripPreservesRelationsProgressAndPresenceAndMergeKeepsExistingAccounts() throws Exception {
        String email = account(); Long first = place(email, "A"); Long second = place(email, "B");
        atlas.saveVisit(email, first, null, new VisitInput(java.time.LocalDate.now(), 4, null, null, null, "QA", "QA private", new java.math.BigDecimal("12.34"), false));
        Long list = lists.create(email, "Tiendas"); lists.add(email, list, first);
        lists.share(email, list, new ListService.Share(true, List.of(), List.of()));
        atlas.saveRoute(email, null, new RouteInput("A pie", List.of(second, first), SavedRoute.Mode.WALKING));
        presence.settings(email, new PresenceService.Settings(PresenceService.Mode.AUTO));
        presence.register(email, first, new PresenceService.Position(42.88, -8.54, 4.0));
        db.update("UPDATE saved_routes SET completed=TRUE,notes='QA ruta' WHERE owner_id=?", users.findByEmail(email).orElseThrow().id);
        var snapshot = mapper.readValue(mapper.writeValueAsBytes(backups.export()), BackupService.Snapshot.class);
        String password = users.findByEmail(email).orElseThrow().passwordHash;
        int originalRows = backups.preview(snapshot).rows();
        backups.restore(new BackupService.Restore(snapshot, BackupService.Mode.REPLACE, "RESTAURAR"));
        assertThat(backups.preview(backups.export()).rows()).isEqualTo(originalRows);
        assertThat(atlas.routes(email).get(0).completed()).isTrue();
        assertThat(atlas.routes(email).get(0).notes()).isEqualTo("QA ruta");
        Long restoredFirst = atlas.places(email).stream().filter(site -> site.name().equals("A")).findFirst().orElseThrow().id();
        assertThat(atlas.visits(email, restoredFirst).get(0).cost).isEqualByComparingTo("12.34");
        assertThat(atlas.routePlaces(email, atlas.routes(email).get(0).id()).stream().map(site -> site.name)).containsExactly("B", "A");
        assertThat(lists.contents(email, lists.lists(email).get(0).id()).places().get(0).name()).isEqualTo("A");
        assertThat(presence.checkins(email)).hasSize(1);
        assertThat(users.findByEmail(email).orElseThrow().passwordHash).isEqualTo(password);
        var changedAccount = users.findByEmail(email).orElseThrow();
        password = encoder.encode("updated-synthetic-123"); changedAccount.passwordHash = password; users.saveAndFlush(changedAccount);
        backups.restore(new BackupService.Restore(snapshot, BackupService.Mode.MERGE, "RESTAURAR"));
        assertThat(atlas.places(email)).hasSize(4);
        assertThat(users.findByEmail(email).orElseThrow().passwordHash).isEqualTo(password);
        assertThat(lists.lists(email)).hasSize(1);
        var invalidOrder = mapper.readValue(mapper.writeValueAsBytes(backups.export()), BackupService.Snapshot.class);
        invalidOrder.tables().get("route_stops").get(0).put("stop_order", 99);
        assertThatThrownBy(() -> backups.preview(invalidOrder)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
    @Test void malformedRestoreCannotPartiallyEraseTheDatabase() throws Exception {
        String email = account(); place(email, "Keep");
        atlas.saveCategory(email, new CategoryInput("Duplicada"));
        var snapshot = mapper.readValue(mapper.writeValueAsBytes(backups.export()), BackupService.Snapshot.class);
        int before = backups.preview(snapshot).rows();
        var duplicate = new LinkedHashMap<>(snapshot.tables().get("custom_categories").get(0));
        duplicate.put("id", 999999L); snapshot.tables().get("custom_categories").add(duplicate);
        assertThatThrownBy(() -> backups.restore(new BackupService.Restore(snapshot, BackupService.Mode.REPLACE, "RESTAURAR")))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(backups.preview(backups.export()).rows()).isEqualTo(before);
        assertThat(atlas.places(email).get(0).name()).isEqualTo("Keep");
        var invalid = mapper.readValue(mapper.writeValueAsBytes(backups.export()), BackupService.Snapshot.class);
        invalid.tables().get("places").get(0).put("owner_id", 999999L);
        assertThatThrownBy(() -> backups.preview(invalid)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var missingAdmin = mapper.readValue(mapper.writeValueAsBytes(backups.export()), BackupService.Snapshot.class);
        missingAdmin.tables().get("app_users").removeIf(row -> row.get("email").equals("backup-admin@example.test"));
        assertThatThrownBy(() -> backups.restore(new BackupService.Restore(missingAdmin, BackupService.Mode.REPLACE, "RESTAURAR")))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(backups.preview(backups.export()).rows()).isEqualTo(before);
    }
}
