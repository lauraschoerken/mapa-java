package com.mapapersonal.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mapapersonal.service.impl.AttachmentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.zip.ZipInputStream;

/**
 * Server-side recovery copies. A single in-process lock prevents concurrent runs. The database is captured with H2's
 * native {@code BACKUP TO} through the application's connection while {@link AttachmentService#capture()} defers file
 * deletions, so the package always contains the database and the files it references from the same point in time.
 * Nothing is published until the package has been fully verified; retention only runs after a successful publish.
 */
@Service
public class ServerBackupService {
    public static final String MARKER = ".entre-sitios-backups";
    private static final String INCOMPLETE = ".incomplete-";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final Logger log = LoggerFactory.getLogger(ServerBackupService.class);

    public enum Failure {
        NOT_CONFIGURED("La copia del servidor no está configurada (BACKUP_DIR)"),
        DESTINATION_MISSING("El destino de copias no existe o el disco no está montado"),
        MARKER_MISSING("Falta la marca del destino de copias; el administrador debe crearla"),
        WRONG_DESTINATION("El destino de copias no puede estar dentro de los datos vivos"),
        NOT_WRITABLE("El destino de copias no admite escritura para el proceso"),
        UNSUPPORTED_DATABASE("La copia automática requiere la base H2 en fichero"),
        LOW_SPACE("Espacio insuficiente en el destino de copias"),
        MISSING_FILE("Falta un adjunto referenciado por la base"),
        CHECKSUM_MISMATCH("Un adjunto no coincide con su registro"),
        VERIFY_FAILED("La copia generada no superó la verificación"),
        BUSY("Ya hay una copia en curso"),
        IO_ERROR("Error de lectura o escritura al crear la copia");
        public final String message;
        Failure(String message) { this.message = message; }
    }
    public static class BackupFailure extends RuntimeException {
        public final Failure code;
        public BackupFailure(Failure code) { super(code.message); this.code = code; }
    }
    public record Copy(String name, String createdAt, long sizeBytes) {}
    public record Attempt(String startedAt, String finishedAt, String trigger, boolean ok, String code, String message, String name) {}
    public record Space(String store, long totalBytes, long usableBytes) {}
    public record Status(boolean configured, boolean scheduleEnabled, String cron, String zone, String nextRun, int retention,
                         String directory, boolean markerPresent, Space space, boolean running, Copy latest, int copies,
                         Attempt lastAttempt, boolean stale, long maxAgeHours) {}
    public record Storage(String label, String dataDirectory, String databaseFile, Long databaseBytes, String mediaDirectory,
                          long attachmentFiles, long attachmentBytes, boolean markerRequired, boolean markerPresent, Space space, Status backup) {}

    private final JdbcTemplate db;
    private final AttachmentService media;
    private final ObjectMapper mapper;
    private final String databaseUrl, user, password, label, cron, zone;
    private final Path directory, dataDirectory;
    private final boolean scheduleEnabled, markerRequired;
    private final int retention;
    private final long minFreeBytes, maxAgeHours;
    private final ReentrantLock running = new ReentrantLock();
    private volatile Attempt last;
    /** Test seam: runs right after the database capture while deletions are still deferred. */
    Runnable afterCapture = () -> {};

    public ServerBackupService(JdbcTemplate db, AttachmentService media, ObjectMapper mapper,
                               @Value("${spring.datasource.url}") String databaseUrl,
                               @Value("${spring.datasource.username:sa}") String user,
                               @Value("${spring.datasource.password:}") String password,
                               @Value("${backup.directory:}") String directory,
                               @Value("${backup.schedule-enabled:false}") boolean scheduleEnabled,
                               @Value("${backup.cron:0 15 2 * * *}") String cron,
                               @Value("${backup.zone:UTC}") String zone,
                               @Value("${backup.retention:7}") int retention,
                               @Value("${backup.min-free-bytes:268435456}") long minFreeBytes,
                               @Value("${backup.max-age-hours:26}") long maxAgeHours,
                               @Value("${storage.data-directory:./data}") String dataDirectory,
                               @Value("${storage.require-marker:false}") boolean markerRequired,
                               @Value("${storage.label:}") String label) {
        this.db = db; this.media = media; this.mapper = mapper; this.databaseUrl = databaseUrl; this.user = user; this.password = password;
        this.directory = directory.isBlank() ? null : Path.of(directory).toAbsolutePath().normalize();
        this.scheduleEnabled = scheduleEnabled; this.cron = cron; this.zone = zone;
        if (retention < 1) throw new IllegalStateException("BACKUP_RETENTION debe ser al menos 1");
        this.retention = retention; this.minFreeBytes = Math.max(0, minFreeBytes); this.maxAgeHours = maxAgeHours;
        this.dataDirectory = Path.of(dataDirectory).toAbsolutePath().normalize(); this.markerRequired = markerRequired; this.label = label.trim();
    }

    public boolean configured() { return directory != null; }
    public boolean scheduleEnabled() { return scheduleEnabled; }
    public String cron() { return cron; }
    public String zone() { return zone; }

    /** Validates the destination; used before enabling the schedule and at the start of every run. */
    public Path destination() {
        if (directory == null) throw new BackupFailure(Failure.NOT_CONFIGURED);
        if (!Files.isDirectory(directory)) throw new BackupFailure(Failure.DESTINATION_MISSING);
        if (!Files.isRegularFile(directory.resolve(MARKER), LinkOption.NOFOLLOW_LINKS)) throw new BackupFailure(Failure.MARKER_MISSING);
        if (directory.startsWith(dataDirectory) || directory.startsWith(media.root()) || dataDirectory.startsWith(directory))
            throw new BackupFailure(Failure.WRONG_DESTINATION);
        if (!Files.isWritable(directory)) throw new BackupFailure(Failure.NOT_WRITABLE);
        Path database = StoragePreflight.databaseFile(databaseUrl);
        if (database == null || !Files.isRegularFile(database)) throw new BackupFailure(Failure.UNSUPPORTED_DATABASE);
        return directory;
    }

    private static boolean posix(Path path) { return Files.getFileAttributeView(path, PosixFileAttributeView.class) != null; }
    private static Path privateDirectory(Path parent) throws IOException {
        return posix(parent) ? Files.createTempDirectory(parent, INCOMPLETE, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            : Files.createTempDirectory(parent, INCOMPLETE);
    }
    private static void privateFile(Path file) throws IOException {
        if (posix(file.getParent())) Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        else Files.createFile(file);
    }
    private static void force(Path path, boolean directory) {
        try (var channel = FileChannel.open(path, StandardOpenOption.READ)) { channel.force(true); }
        catch (IOException error) { if (!directory) throw new java.io.UncheckedIOException(error); }
    }
    private static void deleteTree(Path path) {
        if (path == null || !Files.exists(path)) return;
        try (var paths = Files.walk(path)) {
            for (Path item : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(item);
        } catch (IOException error) { log.warn("Could not remove a temporary backup directory"); }
    }

    public List<Copy> copies() {
        if (directory == null || !Files.isDirectory(directory)) return List.of();
        List<Copy> copies = new ArrayList<>();
        try (var paths = Files.list(directory)) {
            for (Path path : paths.toList()) {
                var match = ServerBackupPackage.NAME.matcher(path.getFileName().toString());
                if (!match.matches() || !Files.isRegularFile(path) || !Files.isRegularFile(path.resolveSibling(path.getFileName() + ".sha256"))) continue;
                Instant created = STAMP.parse(match.group(1), Instant::from);
                copies.add(new Copy(path.getFileName().toString(), created.toString(), Files.size(path)));
            }
        } catch (IOException error) { log.warn("Could not list server backups"); }
        copies.sort(Comparator.comparing(Copy::name).reversed());
        return copies;
    }

    private void retain(Path destination) {
        var copies = copies();
        for (Copy old : copies.subList(Math.min(retention, copies.size()), copies.size())) {
            try {
                Files.deleteIfExists(destination.resolve(old.name() + ".sha256"));
                Files.deleteIfExists(destination.resolve(old.name()));
                log.info("Retention removed server backup {}", old.name());
            } catch (IOException error) { log.warn("Retention could not remove server backup {}", old.name()); }
        }
    }

    private static Path extractCapture(Path h2Backup, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        boolean found = false;
        try (var zip = new ZipInputStream(Files.newInputStream(h2Backup))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (!entry.isDirectory() && entry.getName().endsWith(".mv.db")) {
                    if (found) throw new IOException("Unexpected H2 backup content");
                    Files.copy(zip, target); found = true;
                }
            }
        }
        if (!found) throw new IOException("H2 backup did not contain a database file");
        return target;
    }

    public Attempt run(String trigger) {
        if (!running.tryLock()) return new Attempt(Instant.now().toString(), Instant.now().toString(), trigger, false, Failure.BUSY.name(), Failure.BUSY.message, null);
        Instant started = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Path temp = null;
        Attempt result;
        try {
            Path destination = destination();
            try (var stale = Files.newDirectoryStream(destination, INCOMPLETE + "*")) { for (Path old : stale) deleteTree(old); }
            long attachmentBytes = Objects.requireNonNullElse(db.queryForObject(
                "SELECT COALESCE(SUM(size),0) FROM (SELECT DISTINCT storage_key, size FROM visit_attachments) t", Long.class), 0L);
            long required = 2 * (Files.size(StoragePreflight.databaseFile(databaseUrl)) + attachmentBytes) + minFreeBytes;
            if (Files.getFileStore(destination).getUsableSpace() < required) throw new BackupFailure(Failure.LOW_SPACE);
            String name = "entre-sitios-server-" + STAMP.format(started) + ".zip";
            if (Files.exists(destination.resolve(name))) throw new BackupFailure(Failure.BUSY);
            temp = privateDirectory(destination);
            Path h2Backup = temp.resolve("h2-backup.zip"), database = temp.resolve("database").resolve("mapa.mv.db"), files = temp.resolve("files");
            Files.createDirectories(files);
            ServerBackupPackage.Captured captured;
            try (var capture = media.capture()) {
                db.execute("BACKUP TO '" + h2Backup.toString().replace("'", "''") + "'");
                afterCapture.run();
                extractCapture(h2Backup, database);
                captured = ServerBackupPackage.read(database, user, password);
                for (var file : ServerBackupPackage.files(captured.attachments())) {
                    Path source = media.path(file.key());
                    if (!Files.isRegularFile(source)) throw new BackupFailure(Failure.MISSING_FILE);
                    Files.copy(source, files.resolve(file.key()));
                }
            }
            Files.delete(h2Backup);
            try { media.validateRows(captured.attachments(), files); }
            catch (ResponseStatusException error) { throw new BackupFailure(Failure.CHECKSUM_MISMATCH); }
            var manifest = new ServerBackupPackage.Manifest(ServerBackupPackage.FORMAT, ServerBackupPackage.VERSION, started.toString(),
                Objects.requireNonNullElse(getClass().getPackage().getImplementationVersion(), "dev"), captured.h2Version(), captured.schemaVersion(),
                new ServerBackupPackage.DatabaseEntry(ServerBackupPackage.DATABASE, Files.size(database), ServerBackupPackage.sha256(database)),
                captured.tables(), ServerBackupPackage.files(captured.attachments()));
            Path archive = temp.resolve(name);
            privateFile(archive);
            ServerBackupPackage.write(archive, manifest, database, files, mapper);
            force(archive, false);
            try { ServerBackupPackage.verify(archive, temp.resolve("verify"), media, mapper, user, password); }
            catch (ServerBackupPackage.InvalidPackage error) { log.warn("Server backup verification failed: {}", error.getMessage()); throw new BackupFailure(Failure.VERIFY_FAILED); }
            Path sidecar = temp.resolve(name + ".sha256");
            privateFile(sidecar);
            Files.writeString(sidecar, ServerBackupPackage.sha256(archive) + "  " + name + "\n", StandardCharsets.US_ASCII);
            force(sidecar, false);
            Files.move(archive, destination.resolve(name), StandardCopyOption.ATOMIC_MOVE);
            Files.move(sidecar, destination.resolve(name + ".sha256"), StandardCopyOption.ATOMIC_MOVE);
            force(destination, true);
            log.info("Server backup {} published: {} files, {} bytes", name, manifest.files().size(), Files.size(destination.resolve(name)));
            retain(destination);
            result = new Attempt(started.toString(), Instant.now().toString(), trigger, true, "OK", "Copia verificada y publicada", name);
        } catch (BackupFailure failure) {
            log.warn("Server backup failed: {}", failure.code);
            result = new Attempt(started.toString(), Instant.now().toString(), trigger, false, failure.code.name(), failure.code.message, null);
        } catch (IOException | java.io.UncheckedIOException | java.sql.SQLException | org.springframework.dao.DataAccessException error) {
            boolean full = String.valueOf(error.getMessage()).contains("No space left");
            Failure code = full ? Failure.LOW_SPACE : Failure.IO_ERROR;
            log.warn("Server backup failed: {} ({})", code, error.getClass().getSimpleName());
            result = new Attempt(started.toString(), Instant.now().toString(), trigger, false, code.name(), code.message, null);
        } finally {
            deleteTree(temp);
            running.unlock();
        }
        last = result;
        return result;
    }

    private static Space space(Path path) {
        try {
            var store = Files.getFileStore(path);
            return new Space(store.name(), store.getTotalSpace(), store.getUsableSpace());
        } catch (IOException | RuntimeException error) { return null; }
    }

    public Status status() {
        String next = null;
        try {
            var expression = CronExpression.parse(cron);
            var upcoming = expression.next(ZonedDateTime.now(ZoneId.of(zone)));
            if (upcoming != null && scheduleEnabled) next = upcoming.toInstant().toString();
        } catch (RuntimeException error) { next = null; }
        var copies = copies();
        Copy latest = copies.isEmpty() ? null : copies.get(0);
        boolean stale = scheduleEnabled && (latest == null || Instant.parse(latest.createdAt()).isBefore(Instant.now().minus(Duration.ofHours(maxAgeHours))));
        boolean marker = directory != null && Files.isRegularFile(directory.resolve(MARKER), LinkOption.NOFOLLOW_LINKS);
        return new Status(configured(), scheduleEnabled, cron, zone, next, retention, directory == null ? null : directory.toString(), marker,
            directory != null && Files.isDirectory(directory) ? space(directory) : null, running.isLocked(), latest, copies.size(), last, stale, maxAgeHours);
    }

    public Storage storage() {
        Path database = StoragePreflight.databaseFile(databaseUrl);
        Long databaseBytes = null;
        try { if (database != null && Files.isRegularFile(database)) databaseBytes = Files.size(database); } catch (IOException ignored) { databaseBytes = null; }
        var totals = db.queryForMap("SELECT COUNT(*) AS files, COALESCE(SUM(size),0) AS bytes FROM (SELECT DISTINCT storage_key, size FROM visit_attachments) t");
        boolean markers = Files.isRegularFile(dataDirectory.resolve(StoragePreflight.MARKER), LinkOption.NOFOLLOW_LINKS)
            && (media.root().startsWith(dataDirectory)
                || Files.isRegularFile(media.root().resolve(StoragePreflight.MARKER), LinkOption.NOFOLLOW_LINKS));
        return new Storage(label.isBlank() ? null : label, dataDirectory.toString(), database == null ? null : database.toString(), databaseBytes,
            media.root().toString(), ((Number) totals.get("FILES")).longValue(), ((Number) totals.get("BYTES")).longValue(), markerRequired,
            markers, Files.isDirectory(dataDirectory) ? space(dataDirectory) : null, status());
    }
}
