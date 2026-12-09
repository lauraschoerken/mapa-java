package com.mapapersonal.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mapapersonal.model.*;
import com.mapapersonal.repository.UserRepository;
import com.mapapersonal.service.*;
import com.mapapersonal.service.impl.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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

/** Server copies against a real file-based H2 database with synthetic data in a temporary directory. */
@SpringBootTest(properties = {"admin.email=server-backup-admin@example.test", "admin.initial-password=synthetic-password-123",
    "backup.retention=2", "backup.min-free-bytes=0"})
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.MethodName.class)
class ServerBackupTest {
    static final Path ROOT = temporary(), DATA = ROOT.resolve("data"), MEDIA = ROOT.resolve("media"), BACKUPS = ROOT.resolve("backups");
    static Path temporary() {
        try { return Files.createTempDirectory("entre-sitios-server-backup-"); }
        catch (IOException error) { throw new UncheckedIOException(error); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:h2:file:" + DATA.resolve("mapa") + ";DB_CLOSE_ON_EXIT=FALSE");
        properties.add("media.directory", MEDIA::toString);
        properties.add("storage.data-directory", DATA::toString);
        properties.add("backup.directory", BACKUPS::toString);
    }
    @BeforeAll static void destination() throws IOException {
        Files.createDirectories(BACKUPS);
        if (!Files.exists(BACKUPS.resolve(ServerBackupService.MARKER))) Files.createFile(BACKUPS.resolve(ServerBackupService.MARKER));
    }
    @AfterAll static void cleanup() { delete(ROOT); }
    static void delete(Path path) {
        try (var paths = Files.walk(path)) { for (Path item : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(item); }
        catch (IOException ignored) { /* H2 may still hold the live file on Windows until the JVM exits */ }
    }

    @Autowired ServerBackupService backups;
    @Autowired BackupArchiveService archives;
    @Autowired AttachmentService media;
    @Autowired AtlasService atlas;
    @Autowired SharingService sharing;
    @Autowired UserRepository users;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;

    @AfterEach void reset() throws IOException {
        backups.afterCapture = () -> {};
        if (!Files.exists(BACKUPS.resolve(ServerBackupService.MARKER))) Files.createFile(BACKUPS.resolve(ServerBackupService.MARKER));
    }

    String account() {
        var user = new AppUser(); user.email = UUID.randomUUID() + "@example.test"; user.displayName = "QA";
        user.passwordHash = encoder.encode("synthetic-password-123"); users.saveAndFlush(user); return user.email;
    }
    static byte[] png(int color) throws IOException {
        var image = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB); image.setRGB(0, 0, color);
        var output = new ByteArrayOutputStream(); javax.imageio.ImageIO.write(image, "png", output); return output.toByteArray();
    }
    Visit visit(String email, int color) throws IOException {
        Long place = atlas.savePlace(email, null, new PlaceInput("QA backup", Place.Category.CAFE, "QA", 42.88, -8.54, Place.Status.VISITED, "", false, false)).id();
        var visit = atlas.saveVisit(email, place, null, new VisitInput(LocalDate.now(), 7, 3, 4, 5, "synthetic", "synthetic", null, true));
        media.add(email, place, visit.id, List.of(new MockMultipartFile("photos", "photo.png", "image/png", png(color))),
            List.of(new MockMultipartFile("receipts", "bill.pdf", "application/pdf", "%PDF-1.7\nQA synthetic receipt\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII))));
        return visit;
    }
    List<Path> files(String email, Visit visit) {
        return media.views(List.of(visit)).get(0).attachments().stream().map(item -> media.content(email, item.id()).path()).toList();
    }
    ServerBackupPackage.Manifest verify(String name) throws Exception {
        Path work = Files.createTempDirectory(ROOT, "verify-");
        try { return ServerBackupPackage.verify(BACKUPS.resolve(name), work, media, mapper, "sa", ""); } finally { delete(work); }
    }
    ServerBackupService.Attempt runSuccessfully() throws InterruptedException {
        Thread.sleep(1100);
        var attempt = backups.run("test");
        assertThat(attempt.ok()).as(attempt.code()).isTrue();
        return attempt;
    }
    void assertNoTemporaryFiles() throws IOException {
        try (var listing = Files.list(BACKUPS)) { assertThat(listing.map(path -> path.getFileName().toString())).noneMatch(name -> name.startsWith(".incomplete-")); }
    }
    ServerBackupService service(Path directory, long minFree, boolean schedule) {
        return new ServerBackupService(db, media, mapper, "jdbc:h2:file:" + DATA.resolve("mapa"), "sa", "", directory.toString(), schedule,
            "0 15 2 * * *", "UTC", 2, minFree, 26, DATA.toString(), true, "4 TB");
    }

    @Test void externalMediaMarkerIsIncludedInStorageStatus() throws Exception {
        Files.createDirectories(MEDIA);
        Path dataMarker = DATA.resolve(StoragePreflight.MARKER), mediaMarker = MEDIA.resolve(StoragePreflight.MARKER);
        Files.createFile(dataMarker);
        try {
            assertThat(service(BACKUPS, 0, false).storage().markerPresent()).isFalse();
            Files.createFile(mediaMarker);
            assertThat(service(BACKUPS, 0, false).storage().markerPresent()).isTrue();
        } finally {
            Files.deleteIfExists(dataMarker);
            Files.deleteIfExists(mediaMarker);
        }
    }

    @Test void a_copyContainsSameInstantDatabaseAndSharedFilesOnceAndRestoresIntoANewDirectory() throws Exception {
        String sender = account(), recipient = account();
        var visit = visit(sender, 0x112233);
        sharing.shareVisit(sender, visit.placeId, visit.id, new ShareInput(recipient, null, null, false, true, true));
        var attempt = runSuccessfully();
        assertThat(Files.readString(BACKUPS.resolve(attempt.name() + ".sha256"))).startsWith(ServerBackupPackage.sha256(BACKUPS.resolve(attempt.name())));
        var manifest = verify(attempt.name());
        long rows = db.queryForObject("SELECT COUNT(*) FROM visit_attachments", Long.class);
        long distinct = db.queryForObject("SELECT COUNT(DISTINCT storage_key) FROM visit_attachments", Long.class);
        assertThat(rows).isGreaterThan(distinct);
        assertThat(manifest.files()).hasSize((int) distinct);
        assertThat(manifest.tables().get("visit_attachments")).isEqualTo(rows);

        Path restored = Files.createTempDirectory(ROOT, "restored-");
        try (var zip = new ZipFile(BACKUPS.resolve(attempt.name()).toFile())) {
            Files.copy(zip.getInputStream(zip.getEntry(ServerBackupPackage.DATABASE)), restored.resolve("mapa.mv.db"));
            Files.createDirectories(restored.resolve("media"));
            for (var file : manifest.files()) Files.copy(zip.getInputStream(zip.getEntry("files/" + file.key())), restored.resolve("media").resolve(file.key()));
        }
        var captured = ServerBackupPackage.read(restored.resolve("mapa.mv.db"), "sa", "");
        assertThat(captured.schemaVersion()).isEqualTo(manifest.schemaVersion()).isNotBlank();
        new AttachmentService(null, restored.resolve("media").toString()).validateRows(captured.attachments(), restored.resolve("media"));
        var driver = (java.sql.Driver) Class.forName("org.h2.Driver").getDeclaredConstructor().newInstance();
        var credentials = new Properties(); credentials.put("user", "sa"); credentials.put("password", "");
        try (var connection = driver.connect("jdbc:h2:file:" + restored.resolve("mapa") + ";ACCESS_MODE_DATA=r", credentials);
             var result = connection.createStatement().executeQuery("SELECT id FROM places ORDER BY id")) {
            List<Long> ids = new ArrayList<>(); while (result.next()) ids.add(result.getLong(1));
            assertThat(ids).isEqualTo(db.queryForList("SELECT id FROM places ORDER BY id", Long.class));
        }
        assertNoTemporaryFiles();
    }

    @Test void b_deletionDuringCaptureIsDeferredUntilThePackageIsComplete() throws Exception {
        String email = account(); var visit = visit(email, 0x445566);
        var paths = files(email, visit);
        var keys = paths.stream().map(path -> path.getFileName().toString()).toList();
        backups.afterCapture = () -> {
            atlas.deleteVisit(email, visit.placeId, visit.id);
            assertThat(paths).allSatisfy(path -> assertThat(path).exists());
        };
        var attempt = runSuccessfully();
        assertThat(verify(attempt.name()).files()).extracting(ServerBackupPackage.FileEntry::key).containsAll(keys);
        assertThat(paths).allSatisfy(path -> assertThat(path).doesNotExist());
    }

    @Test void c_restoreDuringCaptureKeepsThePackageConsistentAndCleansReplacedFilesAfterwards() throws Exception {
        String email = account(); visit(email, 0x778899);
        Path zipPath = archives.export();
        var zip = new MockMultipartFile("file", "backup.zip", "application/zip", Files.readAllBytes(zipPath)); archives.cleanup(zipPath.getParent());
        var later = visit(email, 0x99AABB);
        var laterFiles = files(email, later);
        var laterKeys = laterFiles.stream().map(path -> path.getFileName().toString()).toList();
        backups.afterCapture = () -> archives.restore(zip, BackupService.Mode.REPLACE, "RESTAURAR");
        var attempt = runSuccessfully();
        assertThat(verify(attempt.name()).files()).extracting(ServerBackupPackage.FileEntry::key).containsAll(laterKeys);
        assertThat(laterFiles).allSatisfy(path -> assertThat(path).doesNotExist());
    }

    @Test void d_zipExportCaptureDefersDeletionAndOnlyReleasesItAfterwards() throws Exception {
        String email = account(); var visit = visit(email, 0x123456);
        var paths = files(email, visit);
        try (var capture = media.capture()) {
            atlas.deleteVisit(email, visit.placeId, visit.id);
            assertThat(paths).allSatisfy(path -> assertThat(path).exists());
        }
        assertThat(paths).allSatisfy(path -> assertThat(path).doesNotExist());
    }

    @Test void e_missingOrAlteredFilesFailWithoutPublishingOrTouchingPreviousCopies() throws Exception {
        String email = account(); var visit = visit(email, 0x0F0F0F);
        runSuccessfully();
        var before = backups.copies();
        Path photo = files(email, visit).get(0);
        byte[] original = Files.readAllBytes(photo);
        Files.delete(photo);
        Thread.sleep(1100);
        var missing = backups.run("test");
        assertThat(missing.ok()).isFalse(); assertThat(missing.code()).isEqualTo("MISSING_FILE");
        byte[] altered = png(0x00FF00); assertThat(altered).isNotEqualTo(original);
        Files.write(photo, altered);
        Thread.sleep(1100);
        var mismatch = backups.run("test");
        assertThat(mismatch.code()).isEqualTo("CHECKSUM_MISMATCH");
        Files.write(photo, original);
        assertThat(backups.copies()).isEqualTo(before);
        assertThat(backups.status().lastAttempt().ok()).isFalse();
        assertThat(backups.status().latest()).isEqualTo(before.get(0));
        assertNoTemporaryFiles();
    }

    @Test void f_retentionRunsOnlyAfterSuccessAndOnlyOnItsOwnFiles() throws Exception {
        Files.writeString(BACKUPS.resolve("unrelated.zip"), "keep");
        Files.writeString(BACKUPS.resolve("entre-sitios-server-20000101T000000Z.zip"), "orphan without checksum");
        runSuccessfully(); runSuccessfully(); var newest = runSuccessfully();
        var copies = backups.copies();
        assertThat(copies).hasSize(2); assertThat(copies.get(0).name()).isEqualTo(newest.name());
        Files.delete(BACKUPS.resolve(ServerBackupService.MARKER));
        Thread.sleep(1100);
        var failed = backups.run("test");
        assertThat(failed.code()).isEqualTo("MARKER_MISSING");
        assertThat(backups.copies()).isEqualTo(copies);
        assertThat(BACKUPS.resolve("unrelated.zip")).exists();
        assertThat(BACKUPS.resolve("entre-sitios-server-20000101T000000Z.zip")).exists();
    }

    @Test void g_wrongMissingOrFullDestinationsNeverPublish() throws Exception {
        assertThat(service(ROOT.resolve("not-mounted"), 0, false).run("test").code()).isEqualTo("DESTINATION_MISSING");
        Path inside = Files.createDirectories(DATA.resolve("backups-inside-data"));
        Files.writeString(inside.resolve(ServerBackupService.MARKER), "");
        assertThat(service(inside, 0, false).run("test").code()).isEqualTo("WRONG_DESTINATION");
        Path empty = Files.createDirectories(ROOT.resolve("unmarked"));
        assertThat(service(empty, 0, false).run("test").code()).isEqualTo("MARKER_MISSING");
        Path full = Files.createDirectories(ROOT.resolve("full"));
        Files.writeString(full.resolve(ServerBackupService.MARKER), "");
        assertThat(service(full, Long.MAX_VALUE / 4, false).run("test").code()).isEqualTo("LOW_SPACE");
        try (var listing = Files.list(full)) { assertThat(listing.count()).isEqualTo(1); }
        assertThatThrownBy(() -> new ServerBackupScheduler(service(ROOT.resolve("not-mounted"), 0, true)))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("BACKUP_ENABLED");
        var disabled = service(ROOT.resolve("not-mounted"), 0, false);
        assertThatCode(() -> new ServerBackupScheduler(disabled).destroy()).doesNotThrowAnyException();
    }

    @Test void h_corruptIncompleteOrTamperedPackagesAreRejected() throws Exception {
        visit(account(), 0x0A0B0C);
        var attempt = runSuccessfully();
        Path good = BACKUPS.resolve(attempt.name());
        Path work = Files.createTempDirectory(ROOT, "tamper-");
        Path truncated = work.resolve("truncated.zip");
        byte[] bytes = Files.readAllBytes(good);
        Files.write(truncated, Arrays.copyOf(bytes, bytes.length / 2));
        assertThatThrownBy(() -> ServerBackupPackage.verify(truncated, Files.createTempDirectory(work, "v-"), media, mapper, "sa", ""))
            .isInstanceOf(ServerBackupPackage.InvalidPackage.class);
        Path tampered = work.resolve("tampered.zip"), extra = work.resolve("extra.zip"), counts = work.resolve("counts.zip");
        rewrite(good, tampered, (name, data) -> name.startsWith("files/") && name.endsWith(".pdf") ? "%PDF-1.7\nQA tampered receipt\n%%EOF".getBytes() : data, null);
        rewrite(good, extra, (name, data) -> data, "files/../../escape.png");
        rewrite(good, counts, (name, data) -> {
            if (!name.equals(ServerBackupPackage.MANIFEST)) return data;
            try {
                var manifest = mapper.readValue(data, ServerBackupPackage.Manifest.class);
                var tables = new TreeMap<>(manifest.tables()); tables.put("places", tables.get("places") + 1);
                return mapper.writeValueAsBytes(new ServerBackupPackage.Manifest(manifest.format(), manifest.formatVersion(), manifest.createdAt(), manifest.application(),
                    manifest.h2Version(), manifest.schemaVersion(), manifest.database(), tables, manifest.files()));
            } catch (IOException error) { throw new UncheckedIOException(error); }
        }, null);
        for (Path invalid : List.of(tampered, extra, counts)) {
            assertThatThrownBy(() -> ServerBackupPackage.verify(invalid, Files.createTempDirectory(work, "v-"), media, mapper, "sa", ""))
                .as(invalid.getFileName().toString()).isInstanceOf(ServerBackupPackage.InvalidPackage.class);
        }
        delete(work);
    }
    interface Transform { byte[] apply(String name, byte[] data); }
    static void rewrite(Path source, Path target, Transform transform, String extraEntry) throws IOException {
        try (var input = new ZipFile(source.toFile()); var output = new ZipOutputStream(Files.newOutputStream(target))) {
            for (var entries = input.entries(); entries.hasMoreElements(); ) {
                var entry = entries.nextElement();
                output.putNextEntry(new ZipEntry(entry.getName()));
                output.write(transform.apply(entry.getName(), input.getInputStream(entry).readAllBytes())); output.closeEntry();
            }
            if (extraEntry != null) { output.putNextEntry(new ZipEntry(extraEntry)); output.write(new byte[]{1}); output.closeEntry(); }
        }
    }

    @Test void i_storageStatusIsAdminOnlyAndShowsPathsSpaceAndCopies() throws Exception {
        mvc.perform(get("/api/admin/storage").with(user(account()))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/storage").with(user("server-backup-admin@example.test").roles("USER", "ADMIN")))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.dataDirectory").value(DATA.toAbsolutePath().normalize().toString()))
            .andExpect(jsonPath("$.mediaDirectory").value(MEDIA.toAbsolutePath().normalize().toString()))
            .andExpect(jsonPath("$.space.usableBytes").isNumber())
            .andExpect(jsonPath("$.backup.configured").value(true))
            .andExpect(jsonPath("$.backup.scheduleEnabled").value(false))
            .andExpect(jsonPath("$.backup.latest.name").isString());
    }

    @Test void j_localControlSocketRunsTheSameServiceWithoutHttp() throws Exception {
        Path socket = Files.createTempDirectory("es-sock-").resolve("control.sock");
        BackupControlSocket control;
        try { control = new BackupControlSocket(backups, mapper, socket.toString()); }
        catch (IOException | UnsupportedOperationException error) { Assumptions.abort("Unix sockets unavailable: " + error.getMessage()); return; }
        try {
            assertThat(mapper.readTree(BackupControlSocket.send(socket, "STATUS")).path("configured").asBoolean()).isTrue();
            Thread.sleep(1100);
            assertThat(mapper.readTree(BackupControlSocket.send(socket, "BACKUP")).path("ok").asBoolean()).isTrue();
        } finally { control.destroy(); }
    }
}
