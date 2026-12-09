package com.mapapersonal.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

@Service
@Transactional(isolation=Isolation.SERIALIZABLE)
public class BackupArchiveService {
    public static final long MAX_ARCHIVE = 500L * 1024 * 1024;
    private record Staged(Path directory, BackupService.Snapshot snapshot, Set<String> files) {}
    private final BackupService backups;
    private final AttachmentService media;
    private final ObjectMapper mapper;
    public BackupArchiveService(BackupService backups, AttachmentService media, ObjectMapper mapper) {
        this.backups = backups; this.media = media; this.mapper = mapper;
    }
    private ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "El ZIP no es válido o faltan adjuntos. Usa una copia completa de Entre Sitios");
    }
    public void cleanup(Path directory) {
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException error) { LoggerFactory.getLogger(getClass()).error("Could not clean temporary backup files", error); }
    }
    private Set<String> keys(BackupService.Snapshot snapshot) {
        Set<String> keys = new LinkedHashSet<>();
        for (var row : snapshot.tables().get("visit_attachments")) keys.add(row.get("storage_key").toString());
        return keys;
    }
    /**
     * The capture is opened before the database snapshot so that files referenced by it cannot be deleted until the
     * ZIP is complete. Each file is hashed while it is written and must match the captured row.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public Path export() {
        Path directory = null;
        try (var capture = media.capture()) {
            var snapshot = backups.export();
            backups.preview(snapshot, false);
            var keys = keys(snapshot);
            byte[] json = mapper.writeValueAsBytes(snapshot);
            if (json.length > 50 * 1024 * 1024) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "La copia supera 50 MB");
            long size = json.length;
            for (String key : keys) size = Math.addExact(size, Files.size(media.path(key)));
            if (size > MAX_ARCHIVE) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "La copia supera 500 MB");
            media.validateRows(snapshot.tables().get("visit_attachments"), null);
            Map<String, String> expected = new HashMap<>();
            for (var row : snapshot.tables().get("visit_attachments")) expected.put(row.get("storage_key").toString(), row.get("sha256").toString());
            directory = media.temporary(".backup-");
            Path archive = directory.resolve("backup.zip");
            try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
                zip.putNextEntry(new ZipEntry("database.json")); zip.write(json); zip.closeEntry();
                for (String key : keys) {
                    zip.putNextEntry(new ZipEntry("files/" + key));
                    var digest = java.security.MessageDigest.getInstance("SHA-256");
                    try (var input = new java.security.DigestInputStream(Files.newInputStream(media.path(key)), digest)) { input.transferTo(zip); }
                    zip.closeEntry();
                    if (!HexFormat.of().formatHex(digest.digest()).equals(expected.get(key)))
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "Un adjunto cambió durante la copia. Inténtalo de nuevo");
                }
            }
            if (Files.size(archive) > MAX_ARCHIVE) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "La copia supera 500 MB");
            return archive;
        } catch (IOException | java.security.NoSuchAlgorithmException error) {
            if (directory != null) cleanup(directory);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "No se pudo crear la copia ZIP", error);
        } catch (RuntimeException error) {
            if (directory != null) cleanup(directory);
            throw error;
        }
    }
    private Staged read(MultipartFile upload) {
        if (upload.isEmpty() || upload.getSize() > MAX_ARCHIVE) throw invalid();
        Path directory = null;
        try {
            directory = media.temporary(".restore-");
            byte[] json = null; Set<String> files = new HashSet<>();
            long total = 0; int entries = 0;
            try (var zip = new ZipInputStream(upload.getInputStream())) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (++entries > 100001 || entry.isDirectory()) throw invalid();
                    String name = entry.getName();
                    int limit;
                    if (name.equals("database.json")) { if (json != null) throw invalid(); limit = 50 * 1024 * 1024; }
                    else {
                        if (!name.startsWith("files/")) throw invalid();
                        String key = name.substring(6); media.path(key);
                        if (!files.add(key)) throw invalid();
                        limit = AttachmentService.MAX_FILE;
                    }
                    byte[] bytes = zip.readNBytes(limit + 1);
                    total += bytes.length;
                    if (bytes.length == 0 || bytes.length > limit || total > MAX_ARCHIVE) throw invalid();
                    if (name.equals("database.json")) json = bytes;
                    else Files.write(directory.resolve(name.substring(6)), bytes, StandardOpenOption.CREATE_NEW);
                    zip.closeEntry();
                }
            }
            if (json == null) throw invalid();
            var snapshot = backups.normalize(mapper.readValue(json, BackupService.Snapshot.class));
            backups.preview(snapshot, false);
            if (!keys(snapshot).equals(files)) throw invalid();
            media.validateRows(snapshot.tables().get("visit_attachments"), directory);
            return new Staged(directory, snapshot, files);
        } catch (IOException error) {
            if (directory != null) cleanup(directory);
            throw invalid();
        } catch (RuntimeException error) {
            if (directory != null) cleanup(directory);
            throw error;
        }
    }
    public BackupService.Preview preview(MultipartFile file) {
        var staged = read(file);
        try { return backups.preview(staged.snapshot(), false); } finally { cleanup(staged.directory()); }
    }
    public BackupService.Preview restore(MultipartFile file, BackupService.Mode mode, String confirmation) {
        if (mode == null || !"RESTAURAR".equals(confirmation)) throw invalid();
        var staged = read(file);
        List<Path> created = new ArrayList<>(); media.rollbackFiles(created);
        media.lockFiles(staged.files());
        try {
            for (String key : staged.files()) {
                Path destination = media.path(key);
                if (Files.exists(destination)) {
                    if (!Arrays.equals(Files.readAllBytes(destination), Files.readAllBytes(staged.directory().resolve(key)))) throw invalid();
                } else {
                    Files.createFile(destination); created.add(destination);
                    Files.copy(staged.directory().resolve(key), destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            return backups.restore(new BackupService.Restore(staged.snapshot(), mode, confirmation));
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "No se pudieron restaurar los archivos", error);
        } finally { cleanup(staged.directory()); }
    }
}
