package com.mapapersonal.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.mapapersonal.service.impl.AttachmentService;
import org.springframework.web.server.ResponseStatusException;
import java.nio.file.*;
import java.util.*;

/**
 * Operator commands that run without starting the web application:
 * <ul>
 *   <li>{@code backup-now} / {@code backup-status}: ask the running app through its local control socket.</li>
 *   <li>{@code verify-backup <package.zip> [work-dir]}: full verification of a server package.</li>
 *   <li>{@code inspect-data <data-dir>}: counts and attachment checks of a stopped/cold copy (mapa.mv.db + media/).</li>
 * </ul>
 * Output contains counts, sizes, hashes and storage keys, never e-mails or content.
 */
public final class OperatorCommands {
    private static final Set<String> COMMANDS = Set.of("backup-now", "backup-status", "verify-backup", "inspect-data");
    private OperatorCommands() {}

    public static boolean handles(String[] args) { return args.length > 0 && COMMANDS.contains(args[0]); }

    private static String env(String name, String fallback) {
        String value = System.getenv(name); return value == null || value.isBlank() ? fallback : value;
    }

    public static int run(String[] args) {
        var mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        String user = env("DATABASE_USER", "sa"), password = env("DATABASE_PASSWORD", "");
        try {
            switch (args[0]) {
                case "backup-now", "backup-status" -> {
                    String socket = env("BACKUP_CONTROL_SOCKET", "");
                    if (socket.isBlank()) { System.err.println("BACKUP_CONTROL_SOCKET no está configurado"); return 2; }
                    String response = BackupControlSocket.send(Path.of(socket), args[0].equals("backup-now") ? "BACKUP" : "STATUS");
                    System.out.print(response);
                    var tree = mapper.readTree(response);
                    return args[0].equals("backup-status") || tree.path("ok").asBoolean(false) ? 0 : 1;
                }
                case "verify-backup" -> {
                    if (args.length < 2) { System.err.println("Uso: verify-backup <paquete.zip> [directorio-de-trabajo]"); return 2; }
                    Path archive = Path.of(args[1]);
                    Path work = args.length > 2 ? Path.of(args[2]) : Files.createTempDirectory("entre-sitios-verify-");
                    if (args.length > 2) { Files.createDirectories(work); try (var listing = Files.list(work)) { if (listing.findAny().isPresent()) { System.err.println("El directorio de trabajo debe estar vacío"); return 2; } } }
                    try {
                        var manifest = ServerBackupPackage.verify(archive, work, new AttachmentService(null, work.resolve("files").toString()), mapper, user, password);
                        System.out.println(mapper.writeValueAsString(Map.of("ok", true, "createdAt", manifest.createdAt(), "schemaVersion", String.valueOf(manifest.schemaVersion()),
                            "tables", manifest.tables(), "files", manifest.files().size(), "databaseSha256", manifest.database().sha256())));
                        return 0;
                    } catch (ServerBackupPackage.InvalidPackage invalid) {
                        System.out.println(mapper.writeValueAsString(Map.of("ok", false, "message", invalid.getMessage()))); return 1;
                    } finally { deleteTree(work); }
                }
                case "inspect-data" -> {
                    if (args.length < 2) { System.err.println("Uso: inspect-data <directorio-con-mapa.mv.db-y-media>"); return 2; }
                    Path data = Path.of(args[1]).toAbsolutePath().normalize(), media = data.resolve("media");
                    var captured = ServerBackupPackage.read(data.resolve("mapa.mv.db"), user, password);
                    var files = ServerBackupPackage.files(captured.attachments());
                    long missing = files.stream().filter(file -> !Files.isRegularFile(media.resolve(file.key()))).count();
                    boolean valid = missing == 0;
                    if (valid) {
                        try { new AttachmentService(null, media.toString()).validateRows(captured.attachments(), media); }
                        catch (ResponseStatusException error) { valid = false; }
                    }
                    long onDisk;
                    try (var listing = Files.list(media)) { onDisk = listing.filter(path -> AttachmentService.validKey(path.getFileName().toString())).count(); }
                    catch (NoSuchFileException error) { onDisk = 0; }
                    Map<String, Object> report = new LinkedHashMap<>();
                    report.put("ok", valid); report.put("schemaVersion", captured.schemaVersion()); report.put("h2Version", captured.h2Version());
                    report.put("databaseBytes", Files.size(data.resolve("mapa.mv.db"))); report.put("databaseSha256", ServerBackupPackage.sha256(data.resolve("mapa.mv.db")));
                    report.put("tables", captured.tables()); report.put("attachmentRows", captured.attachments().size());
                    report.put("attachmentFiles", files.size()); report.put("attachmentBytes", files.stream().mapToLong(ServerBackupPackage.FileEntry::size).sum());
                    report.put("missingFiles", missing); report.put("mediaFilesOnDisk", onDisk);
                    System.out.println(mapper.writeValueAsString(report));
                    return valid ? 0 : 1;
                }
                default -> { return 2; }
            }
        } catch (java.sql.SQLException error) {
            System.err.println("No se pudo abrir la base H2 (¿la app sigue usando ese fichero o la ruta no es correcta?)"); return 1;
        } catch (Exception error) {
            System.err.println("Error: " + error.getClass().getSimpleName()); return 1;
        }
    }

    private static void deleteTree(Path path) {
        try (var paths = Files.walk(path)) { for (Path item : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(item); }
        catch (Exception ignored) { /* best effort for temporary verification files */ }
    }
}
