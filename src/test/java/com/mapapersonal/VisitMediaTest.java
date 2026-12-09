package com.mapapersonal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mapapersonal.model.*;
import com.mapapersonal.repository.UserRepository;
import com.mapapersonal.service.*;
import com.mapapersonal.service.impl.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.*;
import static com.mapapersonal.web.ApiModels.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:mediaTests;DB_CLOSE_DELAY=-1", "admin.email=media-admin@example.test", "admin.initial-password=synthetic-password-123"})
@AutoConfigureMockMvc
class VisitMediaTest {
    static final Path DIRECTORY = temporary();
    static Path temporary() {
        try { return Files.createTempDirectory("entre-sitios-media-tests-"); }
        catch (IOException error) { throw new UncheckedIOException(error); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry properties) { properties.add("media.directory", DIRECTORY::toString); }
    @AfterAll static void cleanup() throws IOException {
        try (var paths = Files.walk(DIRECTORY)) { for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path); }
    }
    @Autowired AtlasService atlas;
    @Autowired SharingService sharing;
    @Autowired AttachmentService media;
    @Autowired BackupService backups;
    @Autowired BackupArchiveService archives;
    @Autowired ListService lists;
    @Autowired UserRepository users;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    String account() {
        var user = new AppUser(); user.email = UUID.randomUUID() + "@example.test"; user.displayName = "QA";
        user.passwordHash = encoder.encode("synthetic-password-123"); users.saveAndFlush(user); return user.email;
    }
    PlaceInput placeInput() { return new PlaceInput("QA media", Place.Category.CAFE, "QA", 42.88, -8.54, Place.Status.VISITED, "", false, false); }
    VisitInput visitInput(int rating) { return new VisitInput(LocalDate.now(), rating, 3, 4, 5, "private company", "QA experience", null, true); }
    MockMultipartFile photo() throws IOException {
        var output = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", output);
        return new MockMultipartFile("photos", "photo.png", "image/png", output.toByteArray());
    }
    MockMultipartFile receipt() { return new MockMultipartFile("receipts", "bill.pdf", "application/pdf", "%PDF-1.7\nQA synthetic receipt\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII)); }
    Visit add(String email) throws IOException {
        Long place = atlas.savePlace(email, null, placeInput()).id();
        var visit = atlas.saveVisit(email, place, null, visitInput(7));
        media.add(email, place, visit.id, List.of(photo()), List.of(receipt())); return visit;
    }
    @Test void unifiedMultipartSaveReturnsPrivateAttachmentsAndRejectsMissingCsrf() throws Exception {
        String email = account();
        var entry = new MockMultipartFile("entry", "entry.json", "application/json", mapper.writeValueAsBytes(new PlaceEntry(placeInput(), visitInput(7), null, null, false)));
        mvc.perform(multipart("/api/places/entry").file(entry).file(photo()).with(user(email))).andExpect(status().isForbidden());
        var response = mvc.perform(multipart("/api/places/entry").file(entry).file(photo()).file(receipt()).with(user(email)).with(csrf()))
            .andExpect(status().isCreated()).andReturn();
        long place = mapper.readTree(response.getResponse().getContentAsString()).get("id").asLong();
        var visit = atlas.visits(email, place).get(0);
        var attachments = media.views(List.of(visit)).get(0).attachments();
        assertThat(attachments).hasSize(2);
        mvc.perform(get(attachments.get(0).url()).with(user(email))).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store")).andExpect(content().bytes(photo().getBytes()));
        mvc.perform(get(attachments.get(1).url()).with(user(email))).andExpect(status().isOk())
            .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")));
        mvc.perform(get(attachments.get(0).url()).with(user(account()))).andExpect(status().isNotFound());
        mvc.perform(get("/api/places/" + place + "/visits").with(user(email))).andExpect(jsonPath("$[0].attachments.length()").value(2));
    }
    @Test void corruptOversizedAndPhotoPdfUploadsRollBackVisitAndPlaceChanges() throws Exception {
        String email = account();
        var entry = new MockMultipartFile("entry", "entry.json", "application/json", mapper.writeValueAsBytes(new PlaceEntry(placeInput(), visitInput(7), null, null, false)));
        mvc.perform(multipart("/api/places/entry").file(entry).file(new MockMultipartFile("photos", "bad.png", "image/png", new byte[]{1, 2, 3}))
            .with(user(email)).with(csrf())).andExpect(status().isBadRequest());
        assertThat(atlas.places(email)).isEmpty();
        Set<Path> before;
        try (var paths = Files.list(DIRECTORY)) { before = new HashSet<>(paths.toList()); }
        var groupEntry = new MockMultipartFile("entry", "entry.json", "application/json", mapper.writeValueAsBytes(new PlaceEntry(placeInput(), visitInput(7), 999999L, null, false)));
        mvc.perform(multipart("/api/places/entry").file(groupEntry).file(photo()).with(user(email)).with(csrf())).andExpect(status().isNotFound());
        assertThat(atlas.places(email)).isEmpty();
        try (var paths = Files.list(DIRECTORY)) { assertThat(new HashSet<>(paths.toList())).isEqualTo(before); }
        var visit = add(email);
        mvc.perform(multipart("/api/places/" + visit.placeId + "/visits/" + visit.id + "/attachments").with(user(email)).with(csrf()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("Selecciona al menos un archivo"));
        var input = new MockMultipartFile("visit", "visit.json", "application/json", mapper.writeValueAsBytes(visitInput(2)));
        for (var invalid : List.of(new MockMultipartFile("photos", "oversized.png", "image/png", Arrays.copyOf(photo().getBytes(), AttachmentService.MAX_FILE + 1)),
            new MockMultipartFile("photos", "wrong.pdf", "application/pdf", receipt().getBytes()))) {
            mvc.perform(multipart("/api/places/" + visit.placeId + "/visits/" + visit.id).file(input).file(invalid)
                .with(request -> { request.setMethod("PUT"); return request; }).with(user(email)).with(csrf())).andExpect(status().isBadRequest());
            assertThat(atlas.visits(email, visit.placeId).get(0).rating).isEqualTo(7);
        }
        assertThatThrownBy(() -> media.add(email, visit.placeId, visit.id, Collections.nCopies(AttachmentService.MAX_COUNT - 1, photo()), List.of()))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(media.views(List.of(visit)).get(0).attachments()).hasSize(2);
        media.add(email, visit.placeId, visit.id, Collections.nCopies(AttachmentService.MAX_COUNT - 2, photo()), List.of());
        assertThat(media.views(List.of(visit)).get(0).attachments()).hasSize(AttachmentService.MAX_COUNT);
        assertThatThrownBy(() -> media.add(email, visit.placeId, visit.id, List.of(photo()), List.of()))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        long boundaryPlace = atlas.savePlace(email, null, placeInput()).id();
        var boundaryVisit = atlas.saveVisit(email, boundaryPlace, null, visitInput(7));
        var exact = new MockMultipartFile("photos", "boundary.png", "image/png", Arrays.copyOf(photo().getBytes(), AttachmentService.MAX_FILE));
        media.add(email, boundaryPlace, boundaryVisit.id, List.of(exact), List.of());
        assertThat(media.views(List.of(boundaryVisit)).get(0).attachments().get(0).size()).isEqualTo(AttachmentService.MAX_FILE);
        var jpeg = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpeg", jpeg);
        media.add(email, boundaryPlace, boundaryVisit.id, List.of(new MockMultipartFile("photos", "photo.jpg", "image/jpeg", jpeg.toByteArray())), List.of());
        var savedJpeg = media.views(List.of(boundaryVisit)).get(0).attachments().get(1);
        assertThat(savedJpeg.contentType()).isEqualTo("image/jpeg");
        assertThat(Files.readAllBytes(media.content(email, savedJpeg.id()).path())).isEqualTo(jpeg.toByteArray());
    }
    @Test void sharingConsentIsIndependentAndSharedFilesSurviveOriginalDeletion() throws Exception {
        String sender = account(), recipient = account(); var visit = add(sender);
        assertThat(sharing.shareVisit(sender, visit.placeId, visit.id, new ShareInput(recipient, null, null, false)).attachments()).isEmpty();
        var photoCopy = sharing.shareVisit(sender, visit.placeId, visit.id, new ShareInput(recipient, null, null, false, true, false));
        var receiptCopy = sharing.shareVisit(sender, visit.placeId, visit.id, new ShareInput(recipient, null, null, false, false, true));
        assertThat(photoCopy.attachments()).extracting(AttachmentView::kind).containsExactly(AttachmentService.Kind.PHOTO);
        assertThat(receiptCopy.attachments()).extracting(AttachmentView::kind).containsExactly(AttachmentService.Kind.RECEIPT);
        Path file = media.content(recipient, photoCopy.attachments().get(0).id()).path();
        atlas.deleteVisit(sender, visit.placeId, visit.id);
        assertThat(file).exists();
        mvc.perform(get(photoCopy.attachments().get(0).url()).with(user(recipient))).andExpect(status().isOk());
        sharing.deleteReview(sender, photoCopy.id()); assertThat(file).doesNotExist();
        mvc.perform(get(photoCopy.attachments().get(0).url()).with(user(recipient))).andExpect(status().isNotFound());
        var unshared = add(sender);
        var unsharedFiles = media.views(List.of(unshared)).get(0).attachments().stream().map(attachment -> media.content(sender, attachment.id()).path()).toList();
        atlas.deletePlace(sender, unshared.placeId);
        assertThat(unsharedFiles).allSatisfy(path -> assertThat(path).doesNotExist());
    }
    @Test void groupMediaAccessIsRevokedOnLeavingAndPublicListsExposeNoMedia() throws Exception {
        String sender = account(), member = account(); var visit = add(sender);
        var group = sharing.createGroup(sender, new GroupInput("QA group"));
        sharing.joinGroup(member, new JoinGroup(group.inviteCode()));
        var review = sharing.shareVisit(sender, visit.placeId, visit.id, new ShareInput(null, group.id(), null, false, true, true));
        mvc.perform(get(review.attachments().get(0).url()).with(user(member))).andExpect(status().isOk());
        sharing.leaveGroup(member, group.id());
        mvc.perform(get(review.attachments().get(0).url()).with(user(member))).andExpect(status().isNotFound());
        long list = lists.create(sender, "QA list", "coffee"); lists.add(sender, list, visit.placeId);
        lists.share(sender, list, new ListService.Share(true, List.of(), List.of()));
        String token = lists.lists(sender).get(0).publicToken();
        mvc.perform(get("/api/public/lists/" + token)).andExpect(status().isOk()).andExpect(jsonPath("$.icon").value("coffee"))
            .andExpect(jsonPath("$.places[0].attachments").doesNotExist());
        mvc.perform(put("/api/lists/" + list).with(user(sender)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"name\":\"Changed\",\"icon\":\"<script>\"}")).andExpect(status().isBadRequest());
        assertThat(lists.lists(sender).get(0).name()).isEqualTo("QA list");
        sharing.deleteGroup(sender, group.id());
        mvc.perform(get(review.attachments().get(0).url()).with(user(sender))).andExpect(status().isNotFound());
    }
    MockMultipartFile archive(BackupService.Snapshot snapshot, Map<String, byte[]> files) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("database.json")); zip.write(mapper.writeValueAsBytes(snapshot)); zip.closeEntry();
            for (var entry : files.entrySet()) { zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue()); zip.closeEntry(); }
        }
        return new MockMultipartFile("file", "backup.zip", "application/zip", output.toByteArray());
    }
    @Test void zipPreviewDoesNotInstallFilesAndRestorePreservesBytesAndIcons() throws Exception {
        String email = account(); var visit = add(email); lists.create(email, "QA icon", "heart");
        Path path = archives.export();
        var zip = new MockMultipartFile("file", "backup.zip", "application/zip", Files.readAllBytes(path)); archives.cleanup(path.getParent());
        var attachments = media.views(List.of(visit)).get(0).attachments();
        Path photo = media.content(email, attachments.get(0).id()).path();
        atlas.deleteVisit(email, visit.placeId, visit.id); assertThat(photo).doesNotExist();
        assertThat(archives.preview(zip).counts().get("visit_attachments")).isPositive(); assertThat(photo).doesNotExist();
        assertThatThrownBy(() -> backups.preview(mapper.readValue(extractJson(zip), BackupService.Snapshot.class)))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        archives.restore(zip, BackupService.Mode.REPLACE, "RESTAURAR");
        assertThat(Files.readAllBytes(photo)).isEqualTo(photo().getBytes());
        assertThat(lists.lists(email).get(0).icon()).isEqualTo("heart");
        var restored = atlas.visits(email, atlas.places(email).get(0).id()).get(0);
        assertThat(media.views(List.of(restored)).get(0).attachments()).hasSize(2);
    }
    byte[] extractJson(MockMultipartFile file) throws IOException {
        try (var zip = new ZipInputStream(file.getInputStream())) {
            ZipEntry entry; while ((entry = zip.getNextEntry()) != null) if (entry.getName().equals("database.json")) return zip.readAllBytes();
        }
        throw new IOException("Missing test snapshot");
    }
    @Test void failedDatabaseRestoreRollsBackNewlyInstalledFiles() throws Exception {
        String email = account(); var visit = add(email); atlas.saveCategory(email, new CategoryInput("Duplicate"));
        var snapshot = mapper.readValue(mapper.writeValueAsBytes(backups.export()), BackupService.Snapshot.class);
        var category = snapshot.tables().get("custom_categories").stream().filter(row -> row.get("name").equals("Duplicate")).findFirst().orElseThrow();
        var duplicate = new LinkedHashMap<>(category); duplicate.put("id", 999999L); snapshot.tables().get("custom_categories").add(duplicate);
        var files = new HashMap<String, byte[]>();
        for (var row : snapshot.tables().get("visit_attachments")) files.put("files/" + row.get("storage_key"), Files.readAllBytes(media.path(row.get("storage_key").toString())));
        Path path = media.content(email, media.views(List.of(visit)).get(0).attachments().get(0).id()).path();
        atlas.deleteVisit(email, visit.placeId, visit.id); assertThat(path).doesNotExist();
        int before = backups.preview(backups.export()).rows();
        assertThatThrownBy(() -> archives.restore(archive(snapshot, files), BackupService.Mode.REPLACE, "RESTAURAR"))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(path).doesNotExist();
        assertThat(backups.preview(backups.export()).rows()).isEqualTo(before);
    }
    @Test void invitedMembersSeeListReviewsAndPhotosButNeverReceipts() throws Exception {
        String owner = account(), friend = account(), outsider = account();
        var visit = add(owner);
        Long list = lists.create(owner, "Comida", "🍣");
        lists.add(owner, list, visit.placeId);
        var attachments = media.views(List.of(visit)).get(0).attachments();
        var photoUrl = attachments.stream().filter(item -> item.kind() == AttachmentService.Kind.PHOTO).findFirst().orElseThrow().url();
        var receiptUrl = attachments.stream().filter(item -> item.kind() == AttachmentService.Kind.RECEIPT).findFirst().orElseThrow().url();
        mvc.perform(post("/api/lists/" + list + "/members").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + friend + "\"}")).andExpect(status().isNoContent());
        mvc.perform(get(photoUrl).with(user(friend))).andExpect(status().isNotFound());
        mvc.perform(post("/api/invitations/lists/" + list).with(user(friend)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"accept\":true}")).andExpect(status().isNoContent());
        mvc.perform(get("/api/lists/" + list).with(user(friend))).andExpect(status().isOk())
            .andExpect(jsonPath("$.icon").value("🍣")).andExpect(jsonPath("$.places[0].reviews[0].rating").value(7))
            .andExpect(jsonPath("$.places[0].reviews[0].photos.length()").value(1))
            .andExpect(jsonPath("$.places[0].reviews[0].companions").doesNotExist())
            .andExpect(jsonPath("$.places[0].reviews[0].cost").doesNotExist());
        mvc.perform(get(photoUrl).with(user(friend))).andExpect(status().isOk());
        mvc.perform(get(receiptUrl).with(user(friend))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/lists/" + list + "/membership").with(user(friend)).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(photoUrl).with(user(friend))).andExpect(status().isNotFound());

        String group = mvc.perform(post("/api/groups").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Familia\"}"))
            .andReturn().getResponse().getContentAsString();
        long groupId = mapper.readTree(group).get("id").asLong();
        mvc.perform(post("/api/groups/" + groupId + "/invitations").with(user(friend)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + outsider + "\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/groups/" + groupId + "/invitations").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + friend + "\"}")).andExpect(status().isNoContent());
        mvc.perform(post("/api/groups/" + groupId + "/invitations").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + friend + "\"}")).andExpect(status().isConflict());
        mvc.perform(get("/api/invitations").with(user(friend))).andExpect(jsonPath("$.groups[0].id").value(groupId));
        mvc.perform(post("/api/invitations/groups/" + groupId).with(user(friend)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"accept\":true}")).andExpect(status().isNoContent());
        mvc.perform(post("/api/groups/" + groupId + "/lists").with(user(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"listId\":" + list + "}")).andExpect(status().isNoContent());
        mvc.perform(get("/api/groups/" + groupId + "/details").with(user(friend))).andExpect(jsonPath("$.members.length()").value(2))
            .andExpect(jsonPath("$.lists[0].id").value(list)).andExpect(jsonPath("$.pending.length()").value(0));
        mvc.perform(get(photoUrl).with(user(friend))).andExpect(status().isOk());
        mvc.perform(get(receiptUrl).with(user(friend))).andExpect(status().isNotFound());
        mvc.perform(get("/api/groups/" + groupId + "/details").with(user(outsider))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/groups/" + groupId + "/lists/" + list).with(user(owner)).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/lists/" + list).with(user(friend))).andExpect(status().isNotFound());
        mvc.perform(post("/api/invitations/groups/" + groupId).with(user(outsider)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"accept\":true}")).andExpect(status().isNotFound());
        assertThatThrownBy(() -> lists.create(owner, "Mal", "abc")).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
    @Test void zipRejectsTraversalMissingFilesAndTamperingAndAcceptsLegacyJson() throws Exception {
        String email = account(); var visit = add(email);
        var snapshot = mapper.readValue(mapper.writeValueAsBytes(backups.export()), BackupService.Snapshot.class);
        assertThatThrownBy(() -> archives.preview(archive(snapshot, Map.of("../escape.png", photo().getBytes()))))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(() -> archives.preview(archive(snapshot, Map.of()))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var files = new HashMap<String, byte[]>();
        for (var row : snapshot.tables().get("visit_attachments")) files.put("files/" + row.get("storage_key"), Files.readAllBytes(media.path(row.get("storage_key").toString())));
        String key = files.keySet().iterator().next(); files.put(key, new byte[]{1, 2, 3});
        assertThatThrownBy(() -> archives.preview(archive(snapshot, files))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var tooMany = mapper.readValue(mapper.writeValueAsBytes(backups.export()), BackupService.Snapshot.class);
        var attachment = tooMany.tables().get("visit_attachments").stream().filter(row -> visit.id.toString().equals(String.valueOf(row.get("visit_id")))).findFirst().orElseThrow();
        for (int index = 0; index < AttachmentService.MAX_COUNT - 1; index++) {
            var duplicate = new LinkedHashMap<>(attachment); duplicate.put("id", 900000L + index); tooMany.tables().get("visit_attachments").add(duplicate);
        }
        assertThatThrownBy(() -> backups.preview(tooMany, false)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        snapshot.tables().remove("visit_attachments"); snapshot.tables().remove("group_invitations");
        snapshot.tables().get("place_lists").forEach(row -> row.remove("icon")); snapshot.tables().get("list_users").forEach(row -> row.remove("state"));
        var legacy = new BackupService.Snapshot(snapshot.format(), 1, snapshot.tables());
        assertThat(backups.preview(legacy).rows()).isPositive();
        assertThat(backups.normalize(legacy).tables().get("place_lists")).allSatisfy(row -> assertThat(row.get("icon")).isEqualTo("none"));
        assertThat(backups.normalize(legacy).version()).isEqualTo(3);
    }
}
