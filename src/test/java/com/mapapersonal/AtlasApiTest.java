package com.mapapersonal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mapapersonal.model.*;
import com.mapapersonal.repository.UserRepository;
import com.mapapersonal.service.MapProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static com.mapapersonal.web.ApiModels.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:atlas;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@Transactional
class AtlasApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired UserRepository users;
    @MockitoBean MapProvider maps;
    @Autowired com.mapapersonal.service.impl.ListService lists;
    @Autowired com.mapapersonal.service.impl.PresenceService presence;

    @Test
    void anonymousHealthProbeDoesNotCreateSessions() throws Exception {
        var result = mvc.perform(get("/api/health")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP")).andReturn();
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    void register(String email) throws Exception {
        mvc.perform(post("/api/auth/register").with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new Register(email, "password-test-123", "Viajera"))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.passwordHash").doesNotExist());
    }
    Long place(String email, String name) throws Exception {
        String content = mvc.perform(post("/api/places").with(user(email)).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(
                new PlaceInput(name, Place.Category.BAR, "Madrid", 40.4168, -3.7038,
                    Place.Status.WANT_TO_GO, "", false, true))))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(content).get("id").asLong();
    }
    String visit(int rating) throws Exception {
        return mapper.writeValueAsString(Map.of("visitedOn", "2024-06-01", "rating", rating,
            "companions", "Amigas", "notes", "No me gustó el servicio", "cost", 12.50, "wouldReturn", false));
    }

    @Test
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void listsShareLiveContentsWithUsersAndGroupsWithoutPrivateDataAndRevokePublicAccess() throws Exception {
        String owner = "lists-owner@example.test", member = "lists-member@example.test";
        register(owner); register(member); register("lists-outsider@example.test");
        Long list = lists.create(owner, "No volver");
        Long site = place(owner, "Privado");
        mvc.perform(post("/api/lists/" + list + "/places").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"placeId\":" + site + "}")).andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(put("/api/lists/" + list + "/sharing").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new com.mapapersonal.service.impl.ListService.Share(true, List.of(member), List.of()))))
            .andExpect(status().isNoContent()).andExpect(content().string(""));
        String token = lists.lists(owner).get(0).publicToken();
        mvc.perform(get("/api/public/lists/" + token)).andExpect(status().isOk()).andExpect(jsonPath("$.places[0].name").value("Privado"))
            .andExpect(jsonPath("$.places[0].notes").doesNotExist()).andExpect(jsonPath("$.places[0].ratings").doesNotExist())
            .andExpect(jsonPath("$.places[0].reviews.length()").value(0)).andExpect(jsonPath("$.ownerName").doesNotExist());
        mvc.perform(get("/api/lists/" + list).with(user(member))).andExpect(status().isNotFound());
        mvc.perform(get("/api/invitations").with(user(member))).andExpect(jsonPath("$.lists[0].id").value(list))
            .andExpect(jsonPath("$.lists[0].placeCount").value(1));
        assertThat(lists.lists(owner).get(0).members()).singleElement().satisfies(item -> assertThat(item.state()).isEqualTo("PENDING"));
        mvc.perform(post("/api/invitations/lists/" + list).with(user(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"accept\":true}")).andExpect(status().isNoContent());
        mvc.perform(get("/api/invitations").with(user(member))).andExpect(jsonPath("$.lists.length()").value(0));
        mvc.perform(get("/api/lists/" + list).with(user(member))).andExpect(status().isOk());
        lists.share(owner, list, new com.mapapersonal.service.impl.ListService.Share(true, List.of(member), List.of()));
        assertThat(lists.lists(owner).get(0).members().get(0).state()).isEqualTo("ACCEPTED");
        mvc.perform(get("/api/lists/" + list).with(user("lists-outsider@example.test"))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/lists/" + list).with(user(member)).with(csrf())).andExpect(status().isNotFound());
        Long second = place(owner, "Nuevo directo"); lists.add(owner, list, second);
        mvc.perform(get("/api/public/lists/" + token)).andExpect(jsonPath("$.places.length()").value(2));
        lists.share(owner, list, new com.mapapersonal.service.impl.ListService.Share(false, List.of(), List.of()));
        mvc.perform(get("/api/public/lists/" + token)).andExpect(status().isNotFound());
        mvc.perform(get("/api/lists/" + list).with(user(member))).andExpect(status().isNotFound());
        String group = mvc.perform(post("/api/groups").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Listas grupo\"}"))
            .andReturn().getResponse().getContentAsString();
        long groupId = mapper.readTree(group).get("id").asLong();
        mvc.perform(post("/api/groups/join").with(user(member)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new JoinGroup(mapper.readTree(group).get("inviteCode").asText())))).andExpect(status().isOk());
        lists.share(owner, list, new com.mapapersonal.service.impl.ListService.Share(false, List.of(), List.of(groupId)));
        mvc.perform(get("/api/lists/" + list).with(user(member))).andExpect(status().isOk());
        mvc.perform(delete("/api/groups/" + groupId + "/membership").with(user(member)).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/lists/" + list).with(user(member))).andExpect(status().isNotFound());
        Long foreignList = lists.create("lists-outsider@example.test", "Ajena");
        mvc.perform(post("/api/places/entry").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new PlaceEntry(
                new PlaceInput("No debe guardarse", Place.Category.CAFE, "QA", 40.4168, -3.7038, Place.Status.WANT_TO_GO, "", false, false),
                null, null, null, false, List.of(list, foreignList)))))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/places").with(user(owner))).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/lists/" + list).with(user(owner))).andExpect(jsonPath("$.places.length()").value(2));
    }

    @Test
    void presenceIsOptInVeryCloseAndIdempotentWithoutInventingRatingsAndRoutesKeepProgress() throws Exception {
        String email = "presence@example.test"; register(email); register("presence-other@example.test");
        Long site = place(email, "Cerca");
        String point = "{\"latitude\":40.4168,\"longitude\":-3.7038,\"accuracy\":4}";
        mvc.perform(post("/api/places/" + site + "/checkins").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(point))
            .andExpect(status().isConflict());
        mvc.perform(put("/api/presence/settings").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"mode\":\"ASK\"}")).andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(post("/api/places/" + site + "/checkins").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"latitude\":40.4171,\"longitude\":-3.7038,\"accuracy\":4}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/places/" + site + "/checkins").with(user("presence-other@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(point))
            .andExpect(status().isConflict());
        mvc.perform(post("/api/places/" + site + "/checkins").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(point))
            .andExpect(status().isOk()).andExpect(jsonPath("$.checkedAt").exists());
        mvc.perform(post("/api/places/" + site + "/checkins").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(point)).andExpect(status().isOk());
        mvc.perform(get("/api/checkins").with(user(email))).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/places").with(user(email))).andExpect(jsonPath("$[0].status").value("VISITED")).andExpect(jsonPath("$[0].ratings.visitCount").value(0));
        Long second = place(email, "Fin");
        String route = mvc.perform(post("/api/routes").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new RouteInput("Paseo", List.of(site, second), SavedRoute.Mode.WALKING))))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long id = mapper.readTree(route).get("id").asLong();
        mvc.perform(put("/api/routes/" + id + "/progress").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"completed\":true,\"notes\":\"Buen paseo\"}"))
            .andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(put("/api/routes/" + id).with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new RouteInput("Editado", List.of(second, site), SavedRoute.Mode.WALKING))))
            .andExpect(jsonPath("$.completed").value(true)).andExpect(jsonPath("$.notes").value("Buen paseo"));
        mvc.perform(put("/api/places/" + site).with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new PlaceInput("Cerca", Place.Category.CAFE, "QA", 40.4168, -3.7038, Place.Status.WANT_TO_GO, "", false, false))))
            .andExpect(status().isConflict());
    }

    @Test
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void unifiedEntrySavesAnUnratedGroupPlaceOrReviewAndRollsBackDeniedGroups() throws Exception {
        String email = "entry@example.test";
        register(email); register("entry-outsider@example.test");
        String created = mvc.perform(post("/api/groups").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"name\":\"Planes\"}")).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long group = mapper.readTree(created).get("id").asLong();
        PlaceInput input = new PlaceInput("Pendiente conjunto", Place.Category.CINEMA, "Madrid", 40.4, -3.7,
            Place.Status.WANT_TO_GO, "Private place note", true, false);
        String pending = mvc.perform(post("/api/places/entry").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new PlaceEntry(input, null, group, null, false))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("WANT_TO_GO"))
            .andExpect(jsonPath("$.ratings.visitCount").value(0)).andReturn().getResponse().getContentAsString();
        long pendingId = mapper.readTree(pending).get("id").asLong();
        mvc.perform(get("/api/groups/" + group + "/places").with(user(email)))
            .andExpect(jsonPath("$[0].ratings.visitCount").value(0)).andExpect(jsonPath("$[0].ratings.overall").isEmpty())
            .andExpect(jsonPath("$[0].reviews").isEmpty());
        VisitInput review = new VisitInput(java.time.LocalDate.of(2024, 1, 1), 2, 4, 3, 1,
            "Secret companions", "Optional experience", new java.math.BigDecimal("12.50"), false);
        mvc.perform(put("/api/places/" + pendingId + "/entry").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new PlaceEntry(input, review, group, null, false))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VISITED"))
            .andExpect(jsonPath("$.ratings.overall").value(2.0));
        String shared = mvc.perform(get("/api/groups/" + group + "/places").with(user(email)))
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].reviews[0].notes").value(""))
            .andExpect(jsonPath("$[0].ratings.service").value(1.0)).andReturn().getResponse().getContentAsString();
        assertThat(shared).doesNotContain("Private place note", "Secret companions", "12.50", "Optional experience");
        mvc.perform(post("/api/places/entry").with(user("entry-outsider@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(new PlaceEntry(input, review, group, null, true))))
            .andExpect(status().isNotFound());
        mvc.perform(get("/api/places").with(user("entry-outsider@example.test"))).andExpect(content().json("[]"));
    }

    @Test
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void importsRemapOwnedCategoriesAndOrderedRoutesAndRollbackTheEntireBatch() throws Exception {
        String email = "import@example.test"; register(email);
        PlaceInput first = new PlaceInput("Favorito", Place.Category.CUSTOM, "Santiago", 42.8, -8.5, Place.Status.VISITED,
            "", true, true, null, 999999L);
        PlaceInput second = new PlaceInput("Pendiente", Place.Category.BAR, "Madrid", 40.4, -3.7,
            Place.Status.WANT_TO_GO, "", false, false);
        ImportInput input = new ImportInput(List.of(new PortablePlace(first, "Importada"), new PortablePlace(second, null)),
            List.of(new PortableRoute("Paseo", List.of(1, 0, 1), SavedRoute.Mode.WALKING)));
        mvc.perform(post("/api/import").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(input))).andExpect(status().isCreated()).andExpect(jsonPath("$.places").value(2))
            .andExpect(jsonPath("$.routes").value(1));
        String stored = mvc.perform(get("/api/places").with(user(email))).andExpect(jsonPath("$[1].favorite").value(true))
            .andExpect(jsonPath("$[1].recurrent").value(true)).andExpect(jsonPath("$[1].status").value("VISITED"))
            .andExpect(jsonPath("$[1].customCategoryName").value("Importada")).andReturn().getResponse().getContentAsString();
        long a = mapper.readTree(stored).get(1).get("id").asLong(), b = mapper.readTree(stored).get(0).get("id").asLong();
        assertThat(mapper.readTree(stored).get(1).get("customCategoryId").asLong()).isNotEqualTo(999999L);
        mvc.perform(get("/api/routes").with(user(email))).andExpect(jsonPath("$[0].stopIds[0]").value(b))
            .andExpect(jsonPath("$[0].stopIds[1]").value(a)).andExpect(jsonPath("$[0].stopIds[2]").value(b))
            .andExpect(jsonPath("$[0].mode").value("WALKING"));
        ImportInput invalid = new ImportInput(List.of(new PortablePlace(first, "No debe persistir")),
            List.of(new PortableRoute("Inválida", List.of(0, 0), SavedRoute.Mode.DRIVING)));
        mvc.perform(post("/api/import").with(user(email)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(invalid))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/places").with(user(email))).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/categories").with(user(email))).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/routes").with(user(email))).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void realLoginCsrfLogoutAndPasswordHashing() throws Exception {
        mvc.perform(get("/api/places")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden());
        register("login@example.test");
        assertThat(users.findByEmail("login@example.test").orElseThrow().passwordHash).startsWith("$2");
        mvc.perform(post("/api/auth/login").with(csrf()).param("email", "login@example.test").param("password", "wrong"))
            .andExpect(status().isUnauthorized());
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/api/auth/login").with(csrf())
            .param("email", "login@example.test").param("password", "password-test-123"))
            .andExpect(status().isNoContent()).andReturn().getRequest().getSession(false);
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value("login@example.test"));
        mvc.perform(post("/api/auth/logout").session(session).with(csrf())).andExpect(status().isNoContent());
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void visitsAndRoutesArePrivateAndValidated() throws Exception {
        register("one@example.test"); register("two@example.test");
        Long first = place("one@example.test", "Bar primero");
        Long second = place("one@example.test", "Café segundo");
        mvc.perform(get("/api/places").with(user("two@example.test")))
            .andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get("/api/places/" + first + "/visits").with(user("two@example.test"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/places/" + first + "/visits").with(user("one@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(visit(11))).andExpect(status().isBadRequest());
        String body = mvc.perform(post("/api/places/" + first + "/visits").with(user("one@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(visit(1)))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.rating").value(1))
            .andReturn().getResponse().getContentAsString();
        Long visitId = mapper.readTree(body).get("id").asLong();
        mvc.perform(get("/api/places").with(user("one@example.test"))).andExpect(jsonPath("$[1].status").value("VISITED"));
        mvc.perform(delete("/api/places/" + first + "/visits/" + visitId).with(user("two@example.test")).with(csrf()))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/routes").with(user("two@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new RouteInput("Ajena", List.of(first, second)))))
            .andExpect(status().isNotFound());
        String route = mvc.perform(post("/api/routes").with(user("one@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new RouteInput("Mi ruta", List.of(second, first)))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.stopIds[0]").value(second))
            .andReturn().getResponse().getContentAsString();
        Long routeId = mapper.readTree(route).get("id").asLong();
        mvc.perform(post("/api/routes/" + routeId + "/directions").with(user("two@example.test")).with(csrf()))
            .andExpect(status().isNotFound());
        verifyNoInteractions(maps);
        mvc.perform(delete("/api/places/" + first).with(user("one@example.test")).with(csrf())).andExpect(status().isConflict());
        mvc.perform(delete("/api/routes/" + routeId).with(user("one@example.test")).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/places/" + first).with(user("one@example.test")).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/places/" + first + "/visits").with(user("one@example.test"))).andExpect(status().isNotFound());
    }

    @Test
    void directionsReceiveSavedStopOrderAndOrigin() throws Exception {
        register("route@example.test");
        Long first = place("route@example.test", "Primero");
        Long second = place("route@example.test", "Segundo");
        String route = mvc.perform(post("/api/routes").with(user("route@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new RouteInput("Ruta", List.of(second, first)))))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long id = mapper.readTree(route).get("id").asLong();
        when(maps.directions(anyList(), any(), any())).thenReturn(new Directions(1500, 120,
            List.of(List.of(-3.7, 40.4), List.of(-3.6, 40.5)), List.of(new Step("Gira", 100))));
        mvc.perform(post("/api/routes/" + id + "/directions").with(user("route@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"latitude\":40.4,\"longitude\":-3.7}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.coordinates[0][0]").value(-3.7));
        verify(maps).directions(argThat(stops -> stops.get(0).id.equals(second) && stops.get(1).id.equals(first)),
            eq(new Origin(40.4, -3.7)), eq(SavedRoute.Mode.DRIVING));
        mvc.perform(post("/api/routes/" + id + "/directions").with(user("route@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"latitude\":91,\"longitude\":0}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void detailedRatingsAreOptionalValidatedPrivateAndRecomputed() throws Exception {
        register("ratings@example.test"); register("outsider@example.test");
        Long id = place("ratings@example.test", "Lugar valorado");
        mvc.perform(get("/api/places").with(user("ratings@example.test")))
            .andExpect(jsonPath("$[0].ratings.visitCount").value(0))
            .andExpect(jsonPath("$[0].ratings.overall").isEmpty());
        mvc.perform(post("/api/places/" + id + "/visits").with(user("ratings@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(visit(4))).andExpect(status().isCreated());
        String detailed = mapper.writeValueAsString(Map.of("visitedOn", "2024-07-01", "rating", 8,
            "foodRating", 10, "atmosphereRating", 7, "serviceRating", 2,
            "companions", "", "notes", "", "wouldReturn", true));
        String saved = mvc.perform(post("/api/places/" + id + "/visits").with(user("ratings@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(detailed)).andExpect(status().isCreated())
            .andExpect(jsonPath("$.foodRating").value(10)).andReturn().getResponse().getContentAsString();
        long visitId = mapper.readTree(saved).get("id").asLong();
        mvc.perform(get("/api/places").with(user("ratings@example.test")))
            .andExpect(jsonPath("$[0].ratings.visitCount").value(2))
            .andExpect(jsonPath("$[0].ratings.overall").value(6.0))
            .andExpect(jsonPath("$[0].ratings.food").value(10.0))
            .andExpect(jsonPath("$[0].ratings.service").value(2.0));
        mvc.perform(get("/api/places").with(user("outsider@example.test"))).andExpect(content().json("[]"));
        mvc.perform(put("/api/places/" + id + "/visits/" + visitId).with(user("outsider@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(detailed)).andExpect(status().isNotFound());
        mvc.perform(put("/api/places/" + id + "/visits/" + visitId).with(user("ratings@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(detailed.replace("\"foodRating\":10", "\"foodRating\":0")))
            .andExpect(status().isBadRequest());
        mvc.perform(put("/api/places/" + id + "/visits/" + visitId).with(user("ratings@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(detailed.replace("\"serviceRating\":2", "\"serviceRating\":11")))
            .andExpect(status().isBadRequest());
        mvc.perform(put("/api/places/" + id + "/visits/" + visitId).with(user("ratings@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(detailed.replace("\"foodRating\":10", "\"foodRating\":6")))
            .andExpect(status().isOk());
        mvc.perform(get("/api/places").with(user("ratings@example.test"))).andExpect(jsonPath("$[0].ratings.food").value(6.0));
        mvc.perform(delete("/api/places/" + id + "/visits/" + visitId).with(user("ratings@example.test")).with(csrf()))
            .andExpect(status().isNoContent());
        mvc.perform(get("/api/places").with(user("ratings@example.test")))
            .andExpect(jsonPath("$[0].ratings.overall").value(4.0))
            .andExpect(jsonPath("$[0].ratings.food").isEmpty());
    }

    @Test
    void reverseRequiresSessionCsrfAndValidCoordinates() throws Exception {
        mvc.perform(post("/api/reverse").with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"latitude\":40,\"longitude\":-3}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/reverse").with(user("user@example.test")).contentType(MediaType.APPLICATION_JSON)
            .content("{\"latitude\":40,\"longitude\":-3}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/reverse").with(user("user@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"latitude\":91,\"longitude\":-3}")).andExpect(status().isBadRequest());
        verifyNoInteractions(maps);
        when(maps.reverse(new Origin(40.0, -3.0))).thenReturn(new ReverseResult("Bar", "Calle", Place.Category.BAR));
        mvc.perform(post("/api/reverse").with(user("user@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"latitude\":40,\"longitude\":-3}")).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Bar"));
    }

    @Test
    void migrationPreservesExistingVisitAndLeavesNewRatingsUnspecified() {
        String url = "jdbc:h2:mem:ratingsMigration;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("1").load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        jdbc.update("INSERT INTO app_users(id,email,display_name,password_hash) VALUES(1,'legacy@example.test','Legacy','hash')");
        jdbc.update("""
            INSERT INTO places(id,owner_id,name,category,address,latitude,longitude,status,notes,favorite,recurrent)
            VALUES(1,1,'Legacy bar','BAR','Old street, Santiago, 15703',40,-3,'VISITED','',FALSE,FALSE)
            """);
        jdbc.update("""
            INSERT INTO visits(place_id,visited_on,rating,companions,notes,would_return)
            VALUES(1,'2024-01-01',1,'Friends','Original memory',FALSE)
            """);
        Flyway.configure().dataSource(url, "sa", "").load().migrate();
        Map<String, Object> row = jdbc.queryForMap("SELECT rating,notes,food_rating,atmosphere_rating,service_rating FROM visits");
        assertThat(row.get("RATING")).isEqualTo(1);
        assertThat(row.get("NOTES")).isEqualTo("Original memory");
        assertThat(row.get("FOOD_RATING")).isNull();
        assertThat(row.get("ATMOSPHERE_RATING")).isNull();
        assertThat(row.get("SERVICE_RATING")).isNull();
        assertThat(jdbc.queryForObject("SELECT address_extra FROM places WHERE id=1", String.class)).isEqualTo("Old street, Santiago, 15703");
        assertThat(jdbc.queryForObject("SELECT address FROM places WHERE id=1", String.class)).isEqualTo("Old street, Santiago, 15703");
    }
    @Test
    void structuredAddressCustomCategoriesAndWalkingModeAreSavedAndPrivate() throws Exception {
        register("fields@example.test"); register("fields-other@example.test");
        String category = mvc.perform(post("/api/categories").with(user("fields@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Mis terrazas\"}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long categoryId = mapper.readTree(category).get("id").asLong();
        mvc.perform(get("/api/categories").with(user("fields-other@example.test"))).andExpect(content().json("[]"));
        mvc.perform(post("/api/categories").with(user("fields@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"mis terrazas\"}")).andExpect(status().isConflict());
        PlaceInput input = new PlaceInput("Terraza", Place.Category.CUSTOM, "", 42.88, -8.54, Place.Status.VISITED, "", false, false,
            new AddressParts("Rúa Mayor", "10", "Centro", "Santiago de Compostela", "Galicia", "15703", "España", ""), categoryId);
        String created = mvc.perform(post("/api/places").with(user("fields@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(input))).andExpect(status().isCreated())
            .andExpect(jsonPath("$.addressParts.city").value("Santiago de Compostela"))
            .andExpect(jsonPath("$.addressParts.postalCode").value("15703"))
            .andExpect(jsonPath("$.customCategoryName").value("Mis terrazas"))
            .andExpect(jsonPath("$.address").value("Rúa Mayor 10, Centro, Santiago de Compostela, Galicia, 15703, España"))
            .andReturn().getResponse().getContentAsString();
        long first = mapper.readTree(created).get("id").asLong();
        mvc.perform(post("/api/places").with(user("fields-other@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(input))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/categories/" + categoryId).with(user("fields@example.test")).with(csrf())).andExpect(status().isConflict());
        long second = place("fields@example.test", "Segundo");
        String route = mvc.perform(post("/api/routes").with(user("fields@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(new RouteInput("Paseo", List.of(first, second), SavedRoute.Mode.WALKING))))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.mode").value("WALKING")).andReturn().getResponse().getContentAsString();
        when(maps.directions(anyList(), any(), eq(SavedRoute.Mode.WALKING))).thenReturn(new Directions(800, 600,
            List.of(List.of(-8.54, 42.88), List.of(-8.55, 42.89)), List.of()));
        mvc.perform(post("/api/routes/" + mapper.readTree(route).get("id").asLong() + "/directions").with(user("fields@example.test")).with(csrf()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.duration").value(600));
        verify(maps).directions(anyList(), isNull(), eq(SavedRoute.Mode.WALKING));
    }
    @Test
    void sharingIsExplicitSnapshotsExcludePrivateFieldsAndCanBeWithdrawn() throws Exception {
        register("sender@example.test"); register("receiver@example.test"); register("unrelated@example.test");
        long id = place("sender@example.test", "Sitio compartido");
        String created = mvc.perform(post("/api/places/" + id + "/visits").with(user("sender@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(visit(2))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long visitId = mapper.readTree(created).get("id").asLong();
        String endpoint = "/api/places/" + id + "/visits/" + visitId + "/share";
        mvc.perform(post(endpoint).with(user("sender@example.test")).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(post(endpoint).with(user("receiver@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"recipientEmail\":\"receiver@example.test\",\"includeNotes\":true}")).andExpect(status().isNotFound());
        String shared = mvc.perform(post(endpoint).with(user("sender@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"recipientEmail\":\"receiver@example.test\",\"includeNotes\":true}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.rating").value(2)).andExpect(jsonPath("$.notes").value("No me gustó el servicio"))
            .andExpect(jsonPath("$.companions").doesNotExist()).andExpect(jsonPath("$.cost").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        long sharedId = mapper.readTree(shared).get("id").asLong();
        mvc.perform(get("/api/shared").with(user("receiver@example.test"))).andExpect(jsonPath("$[0].id").value(sharedId));
        mvc.perform(get("/api/shared").with(user("unrelated@example.test"))).andExpect(content().json("[]"));
        mvc.perform(get("/api/places").with(user("receiver@example.test"))).andExpect(content().json("[]"));
        mvc.perform(delete("/api/shared/" + sharedId).with(user("receiver@example.test")).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/places/" + id + "/visits/" + visitId).with(user("sender@example.test")).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/shared").with(user("receiver@example.test"))).andExpect(jsonPath("$[0].rating").value(2));
        mvc.perform(delete("/api/shared/" + sharedId).with(user("sender@example.test")).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/shared").with(user("receiver@example.test"))).andExpect(content().json("[]"));
    }
    @Test
    void groupsRequireInvitationsAndMembershipAndAggregateOnlySharedReviews() throws Exception {
        register("group-owner@example.test"); register("group-member@example.test"); register("group-outside@example.test");
        String created = mvc.perform(post("/api/groups").with(user("group-owner@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Comer juntos\"}")).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        long groupId = mapper.readTree(created).get("id").asLong();
        String code = mapper.readTree(created).get("inviteCode").asText();
        mvc.perform(get("/api/groups/" + groupId + "/places").with(user("group-outside@example.test"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/groups/join").with(user("group-member@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new JoinGroup(code)))).andExpect(status().isOk())
            .andExpect(jsonPath("$.inviteCode").isEmpty()).andExpect(jsonPath("$.memberCount").value(2));
        long placeId = place("group-owner@example.test", "Bar conjunto");
        String visit = mvc.perform(post("/api/places/" + placeId + "/visits").with(user("group-owner@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(visit(2))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String shared = mvc.perform(post("/api/places/" + placeId + "/visits/" + mapper.readTree(visit).get("id").asLong() + "/share")
            .with(user("group-owner@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"groupId\":" + groupId + ",\"includeNotes\":false}")).andExpect(status().isCreated())
            .andExpect(jsonPath("$.notes").value("")).andReturn().getResponse().getContentAsString();
        long groupPlaceId = mapper.readTree(shared).get("groupPlaceId").asLong();
        String endpoint = "/api/groups/" + groupId + "/places/" + groupPlaceId + "/reviews";
        String review = "{\"visitedOn\":\"2024-01-01\",\"rating\":8,\"serviceRating\":10,\"notes\":\"Buen trato\",\"wouldReturn\":true}";
        mvc.perform(post(endpoint).with(user("group-outside@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(review))
            .andExpect(status().isNotFound());
        mvc.perform(post(endpoint).with(user("group-member@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(review))
            .andExpect(status().isCreated());
        mvc.perform(get("/api/groups/" + groupId + "/places").with(user("group-member@example.test")))
            .andExpect(jsonPath("$[0].ratings.overall").value(5.0)).andExpect(jsonPath("$[0].ratings.service").value(10.0));
        mvc.perform(get("/api/places").with(user("group-owner@example.test"))).andExpect(jsonPath("$[0].ratings.overall").value(2.0));
        long anotherPlace = place("group-member@example.test", "Mi copia del bar");
        String anotherVisit = mvc.perform(post("/api/places/" + anotherPlace + "/visits").with(user("group-member@example.test")).with(csrf())
            .contentType(MediaType.APPLICATION_JSON).content(visit(4))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mvc.perform(post("/api/places/" + anotherPlace + "/visits/" + mapper.readTree(anotherVisit).get("id").asLong() + "/share")
            .with(user("group-member@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"groupId\":" + groupId + ",\"groupPlaceId\":" + groupPlaceId + ",\"includeNotes\":true}"))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("Bar conjunto"));
        mvc.perform(get("/api/groups/" + groupId + "/places").with(user("group-member@example.test")))
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].ratings.visitCount").value(3));
        mvc.perform(post("/api/groups/" + groupId + "/invite").with(user("group-member@example.test")).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(post("/api/groups/" + groupId + "/invite").with(user("group-owner@example.test")).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/groups/join").with(user("group-outside@example.test")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content(mapper.writeValueAsString(new JoinGroup(code)))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/groups/" + groupId + "/membership").with(user("group-member@example.test")).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/groups/" + groupId + "/places").with(user("group-member@example.test"))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/groups/" + groupId).with(user("group-owner@example.test")).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/places/" + placeId + "/visits").with(user("group-owner@example.test"))).andExpect(jsonPath("$[0].rating").value(2));
    }
}
