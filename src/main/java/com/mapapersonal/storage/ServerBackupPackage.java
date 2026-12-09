package com.mapapersonal.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mapapersonal.service.impl.AttachmentService;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/** Format and verification of the server recovery package: manifest.json, database/mapa.mv.db and files/&lt;storage_key&gt;. */
public final class ServerBackupPackage {
    public static final String FORMAT = "entre-sitios-server-backup";
    public static final int VERSION = 1;
    public static final String MANIFEST = "manifest.json";
    public static final String DATABASE = "database/mapa.mv.db";
    public static final Pattern NAME = Pattern.compile("entre-sitios-server-(\\d{8}T\\d{6}Z)\\.zip");
    private static final int MAX_MANIFEST = 16 * 1024 * 1024;

    public record FileEntry(String key, long size, String sha256) {}
    public record DatabaseEntry(String path, long size, String sha256) {}
    public record Manifest(String format, int formatVersion, String createdAt, String application, String h2Version,
                           String schemaVersion, DatabaseEntry database, Map<String, Long> tables, List<FileEntry> files) {}
    public record Captured(Map<String, Long> tables, String schemaVersion, String h2Version, List<Map<String, Object>> attachments) {}

    public static class InvalidPackage extends Exception {
        public InvalidPackage(String message) { super(message); }
    }

    private ServerBackupPackage() {}

    public static String sha256(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            for (int read; (read = input.read(buffer)) > 0; ) digest.update(buffer, 0, read);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    private static Connection open(Path databaseFile, String user, String password) throws SQLException {
        String file = databaseFile.toAbsolutePath().normalize().toString();
        if (!file.endsWith(".mv.db")) throw new SQLException("Not an H2 database file");
        try {
            var driver = (java.sql.Driver) Class.forName("org.h2.Driver").getDeclaredConstructor().newInstance();
            var properties = new Properties(); properties.put("user", user); properties.put("password", password);
            var connection = driver.connect("jdbc:h2:file:" + file.substring(0, file.length() - 6) + ";ACCESS_MODE_DATA=r;IFEXISTS=TRUE", properties);
            if (connection == null) throw new SQLException("H2 driver unavailable");
            return connection;
        } catch (ReflectiveOperationException error) { throw new SQLException("H2 driver unavailable", error); }
    }

    /** Reads table counts, schema version and attachment rows from a captured (not live) H2 file, read-only. */
    public static Captured read(Path databaseFile, String user, String password) throws SQLException {
        try (var connection = open(databaseFile, user, password); var statement = connection.createStatement()) {
            List<String> names = new ArrayList<>();
            try (var rows = statement.executeQuery("SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_TYPE='BASE TABLE' ORDER BY TABLE_NAME")) {
                while (rows.next()) names.add(rows.getString(1));
            }
            Map<String, Long> tables = new TreeMap<>();
            for (String name : names) {
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM \"" + name.replace("\"", "\"\"") + "\"")) {
                    rows.next(); tables.put(name.toLowerCase(Locale.ROOT), rows.getLong(1));
                }
            }
            String schema = null;
            if (names.contains("flyway_schema_history")) {
                try (var rows = statement.executeQuery("SELECT \"version\" FROM \"flyway_schema_history\" WHERE \"success\" AND \"version\" IS NOT NULL ORDER BY \"installed_rank\" DESC LIMIT 1")) {
                    if (rows.next()) schema = rows.getString(1);
                }
            }
            List<Map<String, Object>> attachments = new ArrayList<>();
            if (names.contains("VISIT_ATTACHMENTS")) {
                try (var rows = statement.executeQuery("SELECT storage_key, kind, content_type, size, sha256 FROM visit_attachments ORDER BY id")) {
                    while (rows.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("storage_key", rows.getString(1)); row.put("kind", rows.getString(2)); row.put("content_type", rows.getString(3));
                        row.put("size", rows.getLong(4)); row.put("sha256", rows.getString(5));
                        attachments.add(row);
                    }
                }
            }
            return new Captured(tables, schema, connection.getMetaData().getDatabaseProductVersion(), attachments);
        }
    }

    /** One entry per stored file, even when several rows share the same storage_key. */
    public static List<FileEntry> files(List<Map<String, Object>> attachments) {
        Map<String, FileEntry> files = new TreeMap<>();
        for (var row : attachments) files.putIfAbsent(row.get("storage_key").toString(),
            new FileEntry(row.get("storage_key").toString(), ((Number) row.get("size")).longValue(), row.get("sha256").toString()));
        return List.copyOf(files.values());
    }

    public static void write(Path target, Manifest manifest, Path database, Path files, ObjectMapper mapper) throws IOException {
        try (var zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(target, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)))) {
            zip.setLevel(Deflater.BEST_SPEED);
            zip.putNextEntry(new ZipEntry(MANIFEST)); zip.write(mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest)); zip.closeEntry();
            zip.putNextEntry(new ZipEntry(DATABASE)); Files.copy(database, zip); zip.closeEntry();
            for (var file : manifest.files()) { zip.putNextEntry(new ZipEntry("files/" + file.key())); Files.copy(files.resolve(file.key()), zip); zip.closeEntry(); }
        }
    }

    private static String extract(ZipFile zip, ZipEntry entry, Path target, long limit) throws IOException, InvalidPackage {
        Files.createDirectories(target.getParent());
        try (var input = zip.getInputStream(entry); var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024]; long total = 0;
            for (int read; (read = input.read(buffer)) > 0; ) {
                total += read; if (total > limit) throw new InvalidPackage("Una entrada supera el tamaño esperado");
                digest.update(buffer, 0, read); output.write(buffer, 0, read);
            }
            return total + ":" + HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    /**
     * Fully verifies a package: exact entry set, sizes and SHA-256 against the manifest, the captured H2 opens with the same
     * table counts and schema, and every attachment row (several rows may share a file) matches its file and content type.
     */
    public static Manifest verify(Path archive, Path work, AttachmentService validator, ObjectMapper mapper, String user, String password) throws IOException, InvalidPackage {
        Files.createDirectories(work);
        Manifest manifest;
        try (var zip = new ZipFile(archive.toFile())) {
            Map<String, ZipEntry> entries = new HashMap<>();
            for (var iterator = zip.entries(); iterator.hasMoreElements(); ) {
                var entry = iterator.nextElement();
                if (entry.isDirectory() || entries.put(entry.getName(), entry) != null) throw new InvalidPackage("Entradas duplicadas o directorios en el paquete");
            }
            var manifestEntry = entries.get(MANIFEST);
            if (manifestEntry == null) throw new InvalidPackage("Falta manifest.json");
            try (var input = zip.getInputStream(manifestEntry)) {
                byte[] bytes = input.readNBytes(MAX_MANIFEST + 1);
                if (bytes.length > MAX_MANIFEST) throw new InvalidPackage("manifest.json demasiado grande");
                manifest = mapper.readValue(bytes, Manifest.class);
            } catch (com.fasterxml.jackson.core.JacksonException error) { throw new InvalidPackage("manifest.json no válido"); }
            if (!FORMAT.equals(manifest.format()) || manifest.formatVersion() != VERSION || manifest.database() == null
                || !DATABASE.equals(manifest.database().path()) || manifest.files() == null || manifest.tables() == null)
                throw new InvalidPackage("Formato de copia no reconocido");
            try { Instant.parse(manifest.createdAt()); } catch (RuntimeException error) { throw new InvalidPackage("Fecha de copia no válida"); }
            Set<String> expected = new HashSet<>(List.of(MANIFEST, DATABASE));
            for (var file : manifest.files()) {
                if (!AttachmentService.validKey(file.key()) || !expected.add("files/" + file.key())) throw new InvalidPackage("Nombre de adjunto no válido");
            }
            if (!expected.equals(entries.keySet())) throw new InvalidPackage("El paquete está incompleto o contiene entradas inesperadas");
            String database = extract(zip, entries.get(DATABASE), work.resolve(DATABASE), Long.MAX_VALUE);
            if (!database.equals(manifest.database().size() + ":" + manifest.database().sha256())) throw new InvalidPackage("La base no coincide con el manifiesto");
            for (var file : manifest.files()) {
                String actual = extract(zip, entries.get("files/" + file.key()), work.resolve("files").resolve(file.key()), AttachmentService.MAX_FILE);
                if (!actual.equals(file.size() + ":" + file.sha256())) throw new InvalidPackage("Un adjunto no coincide con el manifiesto");
            }
        } catch (ZipException error) { throw new InvalidPackage("ZIP dañado o incompleto"); }
        Files.createDirectories(work.resolve("files"));
        Captured captured;
        try { captured = read(work.resolve(DATABASE), user, password); }
        catch (SQLException error) { throw new InvalidPackage("La base capturada no se puede abrir"); }
        if (!captured.tables().equals(manifest.tables()) || !Objects.equals(captured.schemaVersion(), manifest.schemaVersion()))
            throw new InvalidPackage("Los recuentos o el esquema de la base no coinciden con el manifiesto");
        if (!files(captured.attachments()).equals(manifest.files())) throw new InvalidPackage("Los adjuntos de la base no coinciden con el manifiesto");
        try { validator.validateRows(captured.attachments(), work.resolve("files")); }
        catch (ResponseStatusException error) { throw new InvalidPackage("Un adjunto no coincide con su registro"); }
        return manifest;
    }
}
