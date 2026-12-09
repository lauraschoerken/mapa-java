package com.mapapersonal.service.impl;

import com.mapapersonal.model.Visit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import static com.mapapersonal.web.ApiModels.*;

@Service
@Transactional
public class AttachmentService {
    public enum Kind { PHOTO, RECEIPT }
    public record Content(Path path, AttachmentView view) {}
    private record Upload(String name, Kind kind, String type, String extension, byte[] bytes) {}
    public static final int MAX_FILE = 8 * 1024 * 1024;
    public static final int MAX_COUNT = 40;
    private static final Logger log = LoggerFactory.getLogger(AttachmentService.class);
    private final JdbcTemplate db;
    private final Path root;
    private final java.util.concurrent.locks.ReentrantLock[] locks = java.util.stream.IntStream.range(0, 64)
        .mapToObj(index -> new java.util.concurrent.locks.ReentrantLock()).toArray(java.util.concurrent.locks.ReentrantLock[]::new);
    private final java.util.concurrent.locks.ReentrantReadWriteLock captureGate = new java.util.concurrent.locks.ReentrantReadWriteLock();
    private final Set<String> deferred = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private int captures;
    public AttachmentService(JdbcTemplate db, @Value("${media.directory:./data/media}") String directory) {
        this.db = db; this.root = Path.of(directory).toAbsolutePath().normalize();
    }
    private ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado el recurso"); }
    private ResponseStatusException invalid() { return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Archivo no válido. Usa JPG, PNG o PDF para las facturas, hasta 8 MB"); }
    private long owner(String email) {
        var ids = db.queryForList("SELECT id FROM app_users WHERE email=?", Long.class, email);
        if (ids.isEmpty()) throw missing(); return ids.get(0);
    }
    private void visit(String email, long placeId, long visitId) {
        if (db.queryForObject("SELECT COUNT(*) FROM visits v JOIN places p ON p.id=v.place_id WHERE v.id=? AND p.id=? AND p.owner_id=?",
            Long.class, visitId, placeId, owner(email)) != 1) throw missing();
        if (db.queryForList("SELECT id FROM visits WHERE id=? FOR UPDATE", Long.class, visitId).isEmpty()) throw missing();
    }
    public static boolean validKey(String key) {
        return key != null && key.matches("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.(jpg|png|pdf)");
    }
    public Path path(String key) {
        if (!validKey(key)) throw invalid();
        return root.resolve(key);
    }
    public Path root() { return root; }
    public Path temporary(String prefix) throws IOException { Files.createDirectories(root); return Files.createTempDirectory(root, prefix); }
    public static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
    private String type(byte[] bytes, Kind kind) {
        if (bytes.length == 0 || bytes.length > MAX_FILE) throw invalid();
        if (kind == Kind.RECEIPT && bytes.length > 8 && new String(bytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-")) {
            String tail = new String(bytes, Math.max(0, bytes.length - 1024), Math.min(1024, bytes.length), java.nio.charset.StandardCharsets.ISO_8859_1);
            if (!tail.contains("%%EOF")) throw invalid();
            return "application/pdf";
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid();
            var reader = readers.next();
            try {
                reader.setInput(input);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!Set.of("jpeg", "png").contains(format)) throw invalid();
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > 10000 || height > 10000 || (long) width * height > 20_000_000) throw invalid();
                if (reader.read(0) == null) throw invalid();
                return format.equals("jpeg") ? "image/jpeg" : "image/png";
            } finally { reader.dispose(); }
        } catch (IOException | IllegalArgumentException error) { throw invalid(); }
    }
    private Upload upload(MultipartFile file, Kind kind) {
        if (file.getSize() > MAX_FILE || file.isEmpty()) throw invalid();
        String name = Objects.requireNonNullElse(file.getOriginalFilename(), "archivo").replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();
        if (name.isBlank() || name.length() > 250 || name.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        try {
            byte[] bytes;
            try (var stream = file.getInputStream()) { bytes = stream.readNBytes(MAX_FILE + 1); }
            String type = type(bytes, kind);
            return new Upload(name, kind, type, type.equals("application/pdf") ? ".pdf" : type.equals("image/png") ? ".png" : ".jpg", bytes);
        } catch (IOException error) { throw invalid(); }
    }
    private void deleteFile(Path file) {
        try { Files.deleteIfExists(file); }
        catch (IOException error) { log.error("Attachment cleanup failed; file retained", error); }
    }
    public void rollbackFiles(List<Path> files) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) throw new IllegalStateException("Attachment writes require a transaction");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { if (status != STATUS_COMMITTED) files.forEach(AttachmentService.this::deleteFile); }
        });
    }
    public interface Capture extends AutoCloseable { @Override void close(); }
    /** While a capture is open, unreferenced files are kept and deleted when the last capture closes. Writes are never blocked. */
    public Capture capture() {
        captureGate.writeLock().lock();
        try { captures++; } finally { captureGate.writeLock().unlock(); }
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        return () -> { if (closed.compareAndSet(false, true)) release(); };
    }
    private void release() {
        boolean last;
        captureGate.writeLock().lock();
        try { last = --captures == 0; } finally { captureGate.writeLock().unlock(); }
        if (!last) return;
        List<String> pending = new ArrayList<>(deferred);
        deferred.removeAll(pending);
        pending.forEach(this::removeIfUnreferenced);
    }
    private void removeIfUnreferenced(String key) {
        captureGate.readLock().lock();
        try {
            if (captures > 0) { deferred.add(key); return; }
            var lock = locks[Math.floorMod(key.hashCode(), locks.length)];
            lock.lock();
            try {
                if (db.queryForObject("SELECT COUNT(*) FROM visit_attachments WHERE storage_key=?", Long.class, key) == 0) deleteFile(path(key));
            } finally { lock.unlock(); }
        } finally { captureGate.readLock().unlock(); }
    }
    public void cleanupAfterCommit(Collection<String> keys) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { new HashSet<>(keys).forEach(AttachmentService.this::removeIfUnreferenced); }
        });
    }
    public void lockFiles(Set<String> keys) {
        var acquired = keys.stream().mapToInt(key -> Math.floorMod(key.hashCode(), locks.length)).distinct().sorted().mapToObj(index -> locks[index]).toList();
        acquired.forEach(java.util.concurrent.locks.ReentrantLock::lock);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { acquired.forEach(java.util.concurrent.locks.ReentrantLock::unlock); }
        });
    }
    public void removingVisit(long id) {
        cleanupAfterCommit(db.queryForList("SELECT storage_key FROM visit_attachments WHERE visit_id=?", String.class, id));
    }
    public void removingPlace(long id) {
        cleanupAfterCommit(db.queryForList("SELECT a.storage_key FROM visit_attachments a JOIN visits v ON v.id=a.visit_id WHERE v.place_id=?", String.class, id));
    }
    public void removingReview(long id) {
        cleanupAfterCommit(db.queryForList("SELECT storage_key FROM visit_attachments WHERE shared_review_id=?", String.class, id));
    }
    public void removingGroup(long id) {
        cleanupAfterCommit(db.queryForList("SELECT a.storage_key FROM visit_attachments a JOIN shared_reviews r ON r.id=a.shared_review_id JOIN group_places p ON p.id=r.group_place_id WHERE p.group_id=?", String.class, id));
    }
    public void add(String email, long placeId, long visitId, List<MultipartFile> photos, List<MultipartFile> receipts) {
        visit(email, placeId, visitId);
        int count = db.queryForObject("SELECT COUNT(*) FROM visit_attachments WHERE visit_id=?", Integer.class, visitId);
        if (count + photos.size() + receipts.size() > MAX_COUNT) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cada visita admite hasta 40 archivos");
        List<Path> created = new ArrayList<>(); rollbackFiles(created);
        long ownerId = owner(email);
        for (Kind kind : Kind.values()) {
            for (MultipartFile pending : kind == Kind.PHOTO ? photos : receipts) {
                Upload upload = upload(pending, kind);
                String key = UUID.randomUUID() + upload.extension();
                Path file = path(key);
                try { Files.createDirectories(root); Files.createFile(file); created.add(file); Files.write(file, upload.bytes()); }
                catch (IOException error) { log.error("Could not store visit attachment", error); throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "No se pudo guardar el archivo"); }
                db.update("INSERT INTO visit_attachments(owner_id,visit_id,storage_key,name,content_type,kind,size,sha256) VALUES (?,?,?,?,?,?,?,?)",
                    ownerId, visitId, key, upload.name(), upload.type(), upload.kind().name(), upload.bytes().length, digest(upload.bytes()));
            }
        }
    }
    private AttachmentView view(java.sql.ResultSet row) throws java.sql.SQLException {
        long id = row.getLong("id");
        return new AttachmentView(id, Kind.valueOf(row.getString("kind")), row.getString("name"), row.getString("content_type"),
            row.getLong("size"), "/api/attachments/" + id);
    }
    public Map<Long, List<String>> placePhotos(long ownerId, Long placeId, int limit) {
        Map<Long, List<String>> photos = new HashMap<>();
        db.query("""
            SELECT v.place_id, a.id FROM visit_attachments a JOIN visits v ON v.id=a.visit_id JOIN places p ON p.id=v.place_id
            WHERE p.owner_id=?""" + (placeId == null ? "" : " AND p.id=?") + " AND a.kind='PHOTO' ORDER BY v.visited_on DESC, v.id DESC, a.id",
            (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            var urls = photos.computeIfAbsent(row.getLong(1), ignored -> new ArrayList<>());
            if (urls.size() < limit) urls.add("/api/attachments/" + row.getLong(2));
        }, placeId == null ? new Object[]{ownerId} : new Object[]{ownerId, placeId});
        return photos;
    }
    public Map<Long, List<AttachmentView>> visitPhotos(Collection<Long> visitIds) {
        if (visitIds.isEmpty()) return Map.of();
        Map<Long, List<AttachmentView>> photos = new HashMap<>();
        db.query("SELECT * FROM visit_attachments WHERE kind='PHOTO' AND visit_id IN (" + String.join(",", Collections.nCopies(visitIds.size(), "?")) + ") ORDER BY id",
            (org.springframework.jdbc.core.RowCallbackHandler) row -> photos.computeIfAbsent(row.getLong("visit_id"), ignored -> new ArrayList<>()).add(view(row)),
            visitIds.toArray());
        return photos;
    }
    public List<AttachmentView> shared(long reviewId) {
        return db.query("SELECT * FROM visit_attachments WHERE shared_review_id=? ORDER BY id", (row, index) -> view(row), reviewId);
    }
    public List<VisitView> views(List<Visit> visits) {
        if (visits.isEmpty()) return List.of();
        Map<Long, List<AttachmentView>> attachments = new HashMap<>();
        org.springframework.jdbc.core.RowCallbackHandler collect = row -> attachments.computeIfAbsent(row.getLong("visit_id"), ignored -> new ArrayList<>()).add(view(row));
        db.query("SELECT * FROM visit_attachments WHERE visit_id IN (" + String.join(",", Collections.nCopies(visits.size(), "?")) + ") ORDER BY id",
            collect, visits.stream().map(visit -> visit.id).toArray());
        return visits.stream().map(visit -> new VisitView(visit.id, visit.placeId, visit.visitedOn, visit.rating, visit.foodRating,
            visit.atmosphereRating, visit.serviceRating, visit.companions, visit.notes, visit.cost, visit.wouldReturn,
            attachments.getOrDefault(visit.id, List.of()))).toList();
    }
    public void share(long visitId, long reviewId, boolean photos, boolean receipts) {
        if (db.queryForList("SELECT id FROM visits WHERE id=? FOR UPDATE", Long.class, visitId).isEmpty()) throw missing();
        db.update("""
            INSERT INTO visit_attachments(owner_id,shared_review_id,storage_key,name,content_type,kind,size,sha256)
            SELECT owner_id,?,storage_key,name,content_type,kind,size,sha256 FROM visit_attachments
            WHERE visit_id=? AND ((kind='PHOTO' AND ?) OR (kind='RECEIPT' AND ?))
            """, reviewId, visitId, photos, receipts);
    }
    public Content content(String email, long id) {
        long userId = owner(email);
        var rows = db.query("""
            SELECT a.* FROM visit_attachments a LEFT JOIN shared_reviews r ON r.id=a.shared_review_id
            LEFT JOIN group_places gp ON gp.id=r.group_place_id WHERE a.id=? AND (a.owner_id=? OR
            r.recipient_id=? OR EXISTS(SELECT 1 FROM group_members m WHERE m.group_id=gp.group_id AND m.user_id=?)
            OR (a.kind='PHOTO' AND EXISTS(SELECT 1 FROM visits v JOIN list_places lp ON lp.place_id=v.place_id WHERE v.id=a.visit_id AND (
                EXISTS(SELECT 1 FROM list_users u WHERE u.list_id=lp.list_id AND u.user_id=? AND u.state='ACCEPTED')
                OR EXISTS(SELECT 1 FROM list_groups g JOIN group_members m ON m.group_id=g.group_id WHERE g.list_id=lp.list_id AND m.user_id=?)))))
            """, (row, index) -> new Content(path(row.getString("storage_key")), view(row)), id, userId, userId, userId, userId, userId);
        if (rows.isEmpty()) throw missing();
        Content content = rows.get(0);
        if (!Files.isRegularFile(content.path())) { log.error("Stored attachment is missing"); throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "No se encuentra el archivo guardado"); }
        return content;
    }
    public void delete(String email, long placeId, long visitId, long id) {
        visit(email, placeId, visitId);
        var keys = db.queryForList("SELECT storage_key FROM visit_attachments WHERE id=? AND visit_id=?", String.class, id, visitId);
        if (db.update("DELETE FROM visit_attachments WHERE id=? AND visit_id=?", id, visitId) != 1) throw missing();
        cleanupAfterCommit(keys);
    }
    public void validateRows(List<Map<String, Object>> rows, Path directory) {
        Map<String, List<Object>> verified = new HashMap<>();
        for (var row : rows) {
            try {
                Kind kind = Kind.valueOf(row.get("kind").toString());
                String key = row.get("storage_key").toString(); path(key);
                Path file = directory == null ? path(key) : directory.resolve(key);
                long size = new java.math.BigDecimal(row.get("size").toString()).longValueExact();
                List<Object> signature = List.of(kind, row.get("content_type"), size, row.get("sha256"));
                var previous = verified.putIfAbsent(key, signature);
                if (previous != null) { if (!previous.equals(signature)) throw invalid(); continue; }
                if (size < 1 || size > MAX_FILE || Files.size(file) != size) throw invalid();
                byte[] bytes = Files.readAllBytes(file);
                String type = type(bytes, kind);
                String extension = type.equals("application/pdf") ? ".pdf" : type.equals("image/png") ? ".png" : ".jpg";
                if (!key.endsWith(extension) || !type.equals(row.get("content_type")) || !digest(bytes).equals(row.get("sha256"))) throw invalid();
            } catch (IOException | IllegalArgumentException | ArithmeticException error) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La copia necesita los adjuntos originales. Usa el ZIP completo");
            }
        }
    }
}
