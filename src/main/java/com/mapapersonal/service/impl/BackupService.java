package com.mapapersonal.service.impl;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.sql.Types;
import java.time.*;
import java.util.*;

@Service
@Transactional(isolation = Isolation.SERIALIZABLE)
public class BackupService {
    public enum Mode { MERGE, REPLACE }
    public record Snapshot(String format, int version, Map<String, List<Map<String, Object>>> tables) {}
    public record Restore(Snapshot backup, Mode mode, String confirmation) {}
    public record Preview(int rows, int existingUsers, Map<String, Integer> counts) {}
    private record Column(String name, int type, int size, int scale, boolean nullable) {}
    private static final List<String> TABLES = List.of("app_users", "custom_categories", "places", "visits", "saved_routes", "route_stops",
        "review_groups", "group_members", "group_places", "shared_reviews", "place_lists", "list_places", "list_users", "list_groups", "presence_settings", "place_checkins", "visit_attachments", "group_invitations");
    private static final Map<String, String> REFERENCES = Map.ofEntries(
        Map.entry("owner_id", "app_users"), Map.entry("sender_id", "app_users"), Map.entry("recipient_id", "app_users"),
        Map.entry("user_id", "app_users"), Map.entry("custom_category_id", "custom_categories"), Map.entry("place_id", "places"),
        Map.entry("source_place_id", "places"), Map.entry("route_id", "saved_routes"), Map.entry("group_id", "review_groups"),
        Map.entry("group_place_id", "group_places"), Map.entry("list_id", "place_lists"), Map.entry("visit_id", "visits"), Map.entry("shared_review_id", "shared_reviews"));
    private final JdbcTemplate db;
    private final String adminEmail;
    private final AttachmentService media;
    public BackupService(JdbcTemplate db, @Value("${admin.email:}") String adminEmail, AttachmentService media) { this.db = db; this.adminEmail = adminEmail.trim().toLowerCase(Locale.ROOT); this.media = media; }
    public Snapshot export() {
        Map<String, List<Map<String, Object>>> data = new LinkedHashMap<>();
        for (String table : TABLES) {
            List<Map<String, Object>> rows = db.query("SELECT * FROM " + table, (rs, index) -> {
                Map<String, Object> row = new LinkedHashMap<>();
                var metadata = rs.getMetaData();
                for (int column = 1; column <= metadata.getColumnCount(); column++) {
                    Object value = rs.getObject(column);
                    if (value instanceof java.sql.Date date) value = date.toLocalDate().toString();
                    if (value instanceof OffsetDateTime date) value = date.toString();
                    row.put(metadata.getColumnName(column).toLowerCase(Locale.ROOT), value);
                }
                return row;
            });
            data.put(table, rows);
        }
        return new Snapshot("entre-sitios-backup", 3, data);
    }
    private List<Map<String, Object>> withDefault(List<Map<String, Object>> rows, String column, Object value) {
        if (rows == null) throw invalid();
        return rows.stream().map(row -> {
            if (row == null) throw invalid();
            Map<String, Object> copy = new LinkedHashMap<>(row); copy.putIfAbsent(column, value); return copy;
        }).toList();
    }
    public Snapshot normalize(Snapshot input) {
        if (input == null || !"entre-sitios-backup".equals(input.format()) || input.tables() == null) throw invalid();
        int tables = switch (input.version()) { case 3 -> TABLES.size(); case 2 -> TABLES.size() - 1; case 1 -> TABLES.size() - 2; default -> throw invalid(); };
        if (!input.tables().keySet().equals(new HashSet<>(TABLES.subList(0, tables)))) throw invalid();
        if (input.version() == 3) return input;
        Map<String, List<Map<String, Object>>> data = new LinkedHashMap<>(input.tables());
        if (input.version() == 1) {
            data.put("place_lists", withDefault(data.get("place_lists"), "icon", "none"));
            data.put("visit_attachments", List.of());
        }
        data.put("list_users", withDefault(data.get("list_users"), "state", "ACCEPTED"));
        data.put("group_invitations", List.of());
        return new Snapshot(input.format(), 3, data);
    }
    private List<Column> columns(String table) {
        return db.query("SELECT * FROM " + table + " WHERE 1=0", rs -> {
            List<Column> columns = new ArrayList<>();
            var meta = rs.getMetaData();
            for (int i = 1; i <= meta.getColumnCount(); i++)
                columns.add(new Column(meta.getColumnName(i).toLowerCase(Locale.ROOT), meta.getColumnType(i), meta.getPrecision(i), meta.getScale(i), meta.isNullable(i) != java.sql.ResultSetMetaData.columnNoNulls));
            return columns;
        });
    }
    private ResponseStatusException invalid() { return new ResponseStatusException(HttpStatus.BAD_REQUEST, "La copia no es válida o no corresponde a esta versión"); }
    private long id(Object value) {
        try { return new BigDecimal(value.toString()).longValueExact(); }
        catch (NumberFormatException | ArithmeticException error) { throw invalid(); }
    }
    private Object typed(Object value, Column column) {
        if (value == null) { if (!column.nullable()) throw invalid(); return null; }
        try {
            return switch (column.type()) {
                case Types.BIGINT, Types.INTEGER, Types.SMALLINT -> {
                    BigDecimal number = new BigDecimal(value.toString());
                    long parsed = number.longValueExact();
                    if (column.type() == Types.INTEGER && (parsed > Integer.MAX_VALUE || parsed < Integer.MIN_VALUE)) throw invalid();
                    if (column.type() == Types.SMALLINT && (parsed > Short.MAX_VALUE || parsed < Short.MIN_VALUE)) throw invalid();
                    yield parsed;
                }
                case Types.DOUBLE, Types.FLOAT, Types.REAL -> {
                    double number = Double.parseDouble(value.toString()); if (!Double.isFinite(number)) throw invalid(); yield number;
                }
                case Types.NUMERIC, Types.DECIMAL -> {
                    BigDecimal number = new BigDecimal(value.toString()).setScale(column.scale(), java.math.RoundingMode.UNNECESSARY);
                    if (number.precision() > column.size()) throw invalid();
                    yield number;
                }
                case Types.BOOLEAN, Types.BIT -> { if (!(value instanceof Boolean)) throw invalid(); yield value; }
                case Types.DATE -> LocalDate.parse(value.toString());
                case Types.TIMESTAMP_WITH_TIMEZONE -> OffsetDateTime.parse(value.toString());
                case Types.VARCHAR, Types.CHAR, Types.LONGVARCHAR -> {
                    if (!(value instanceof String text) || text.length() > column.size()) throw invalid(); yield value;
                }
                default -> throw invalid();
            };
        } catch (NumberFormatException | ArithmeticException | java.time.format.DateTimeParseException error) { throw invalid(); }
    }
    public Preview preview(Snapshot input) {
        return preview(input, true);
    }
    public Preview preview(Snapshot input, boolean verifyFiles) {
        input = normalize(input);
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Integer> attachmentCounts = new HashMap<>();
        int total = 0;
        for (String table : TABLES) {
            List<Map<String, Object>> rows = input.tables().get(table);
            if (rows == null) throw invalid();
            total += rows.size(); if (total > 100000) throw invalid();
            List<Column> columns = columns(table);
            Set<String> names = new HashSet<>(columns.stream().map(Column::name).toList());
            Set<Long> ids = new HashSet<>();
            for (Map<String, Object> row : rows) {
                if (row == null || !row.keySet().equals(names)) throw invalid();
                for (Column column : columns) typed(row.get(column.name()), column);
                if (row.containsKey("name") && row.get("name").toString().isBlank()) throw invalid();
                if (row.containsKey("category") && !EnumSet.allOf(com.mapapersonal.model.Place.Category.class).stream().anyMatch(value -> value.name().equals(row.get("category")))) throw invalid();
                if (table.equals("places") && ("CUSTOM".equals(row.get("category")) != (row.get("custom_category_id") != null))) throw invalid();
                if (row.containsKey("status") && !Set.of("VISITED", "WANT_TO_GO").contains(row.get("status"))) throw invalid();
                if (row.get("cost") != null && new BigDecimal(row.get("cost").toString()).signum() < 0) throw invalid();
                if (table.equals("place_checkins") && (Double.parseDouble(row.get("accuracy").toString()) < 0 || Double.parseDouble(row.get("accuracy").toString()) > 15)) throw invalid();
                if (table.equals("saved_routes") && !Set.of("DRIVING", "WALKING").contains(row.get("mode"))) throw invalid();
                if (table.equals("presence_settings") && !Set.of("OFF", "ASK", "AUTO").contains(row.get("mode"))) throw invalid();
                if (table.equals("place_lists") && !ListService.validIcon(row.get("icon"))) throw invalid();
                if (table.equals("list_users") && !Set.of("PENDING", "ACCEPTED").contains(row.get("state"))) throw invalid();
                if (table.equals("visit_attachments")) {
                    if (!Set.of("PHOTO", "RECEIPT").contains(row.get("kind")) || (row.get("visit_id") == null) == (row.get("shared_review_id") == null)) throw invalid();
                    String target = row.get("visit_id") == null ? "review:" + id(row.get("shared_review_id")) : "visit:" + id(row.get("visit_id"));
                    if (attachmentCounts.merge(target, 1, Integer::sum) > AttachmentService.MAX_COUNT) throw invalid();
                    if (id(row.get("size")) < 1 || id(row.get("size")) > AttachmentService.MAX_FILE) throw invalid();
                    media.path(row.get("storage_key").toString());
                    if (!row.get("sha256").toString().matches("[0-9a-f]{64}") || row.get("name").toString().codePoints().anyMatch(Character::isISOControl)) throw invalid();
                }
                for (String field : List.of("rating", "food_rating", "atmosphere_rating", "service_rating")) {
                    if (row.get(field) != null) {
                        int value = new BigDecimal(row.get(field).toString()).intValueExact();
                        if (value < 1 || value > 10) throw invalid();
                    }
                }
                if (row.containsKey("latitude") && (Math.abs(Double.parseDouble(row.get("latitude").toString())) > 90 || Math.abs(Double.parseDouble(row.get("longitude").toString())) > 180)) throw invalid();
                if (row.containsKey("id")) {
                    long id = new BigDecimal(row.get("id").toString()).longValueExact();
                    if (id <= 0 || !ids.add(id)) throw invalid();
                }
            }
            counts.put(table, rows.size());
        }
        Map<String, Map<Long, Map<String, Object>>> indexed = new HashMap<>();
        for (String table : TABLES) {
            Map<Long, Map<String, Object>> rows = new HashMap<>();
            for (Map<String, Object> row : input.tables().get(table)) {
                if (row.containsKey("id")) rows.put(new BigDecimal(row.get("id").toString()).longValueExact(), row);
            }
            indexed.put(table, rows);
        }
        Map<Long, SortedMap<Long, Long>> stops = new HashMap<>();
        for (String table : TABLES) {
            for (Map<String, Object> row : input.tables().get(table)) {
                for (Map.Entry<String, String> ref : REFERENCES.entrySet()) {
                    if (row.get(ref.getKey()) == null) continue;
                    long id = new BigDecimal(row.get(ref.getKey()).toString()).longValueExact();
                    if (!ref.getKey().equals("source_place_id") && !indexed.get(ref.getValue()).containsKey(id)) throw invalid();
                }
                if (row.containsKey("custom_category_id") && row.get("custom_category_id") != null
                    && id(row.get("owner_id")) != id(indexed.get("custom_categories").get(id(row.get("custom_category_id"))).get("owner_id"))) throw invalid();
                if (table.equals("route_stops")) {
                    var route = indexed.get("saved_routes").get(id(row.get("route_id")));
                    var place = indexed.get("places").get(id(row.get("place_id")));
                    if (id(route.get("owner_id")) != id(place.get("owner_id"))) throw invalid();
                    if (stops.computeIfAbsent(id(row.get("route_id")), key -> new TreeMap<>())
                        .putIfAbsent(id(row.get("stop_order")), id(row.get("place_id"))) != null) throw invalid();
                }
                if (table.equals("list_places")) {
                    var list = indexed.get("place_lists").get(id(row.get("list_id")));
                    var place = indexed.get("places").get(id(row.get("place_id")));
                    if (id(list.get("owner_id")) != id(place.get("owner_id"))) throw invalid();
                }
                if (table.equals("visit_attachments")) {
                    long uploader;
                    if (row.get("visit_id") != null) {
                        var visit = indexed.get("visits").get(id(row.get("visit_id")));
                        uploader = id(indexed.get("places").get(id(visit.get("place_id"))).get("owner_id"));
                    } else uploader = id(indexed.get("shared_reviews").get(id(row.get("shared_review_id"))).get("sender_id"));
                    if (uploader != id(row.get("owner_id"))) throw invalid();
                }
            }
        }
        for (Long routeId : indexed.get("saved_routes").keySet()) {
            SortedMap<Long, Long> ordered = stops.get(routeId);
            if (ordered == null || ordered.size() < 2 || ordered.size() > 12) throw invalid();
            long expected = 0; Long previous = null;
            for (Map.Entry<Long, Long> stop : ordered.entrySet()) {
                if (stop.getKey() != expected++ || stop.getValue().equals(previous)) throw invalid();
                previous = stop.getValue();
            }
        }
        int existing = 0;
        for (Map<String, Object> user : input.tables().get("app_users")) {
            String email = user.get("email").toString();
            if (!email.equals(email.trim().toLowerCase(Locale.ROOT)) || !email.contains("@")
                || !user.get("password_hash").toString().matches("^\\$2[aby]\\$\\d{2}\\$.{53}$")) throw invalid();
            if (db.queryForObject("SELECT COUNT(*) FROM app_users WHERE email=?", Long.class, email) > 0) existing++;
        }
        if (verifyFiles) media.validateRows(input.tables().get("visit_attachments"), null);
        return new Preview(total, existing, counts);
    }
    public Preview restore(Restore request) {
        try { return apply(request); }
        catch (org.springframework.dao.DataIntegrityViolationException error) { throw invalid(); }
    }
    private Preview apply(Restore request) {
        if (request == null || request.mode() == null || !"RESTAURAR".equals(request.confirmation())) throw invalid();
        request = new Restore(normalize(request.backup()), request.mode(), request.confirmation());
        Preview preview = preview(request.backup());
        if (request.mode() == Mode.REPLACE) {
            media.cleanupAfterCommit(db.queryForList("SELECT DISTINCT storage_key FROM visit_attachments", String.class));
            if (!adminEmail.isBlank() && request.backup().tables().get("app_users").stream().noneMatch(row -> adminEmail.equals(row.get("email"))))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La copia debe incluir la cuenta administradora configurada");
            List<String> reverse = new ArrayList<>(TABLES); Collections.reverse(reverse);
            for (String table : reverse) db.update("DELETE FROM " + table);
        }
        Map<String, Map<Long, Long>> ids = new HashMap<>();
        for (String table : TABLES) {
            Map<Long, Long> mapped = new HashMap<>(); ids.put(table, mapped);
            List<Column> columns = columns(table);
            for (Map<String, Object> source : request.backup().tables().get(table)) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (Column column : columns) row.put(column.name(), typed(source.get(column.name()), column));
                Long oldId = row.containsKey("id") ? ((Number) row.remove("id")).longValue() : null;
                for (String name : new ArrayList<>(row.keySet())) {
                    if (REFERENCES.containsKey(name) && row.get(name) != null) {
                        long old = ((Number) row.get(name)).longValue();
                        Long next = ids.getOrDefault(REFERENCES.get(name), Map.of()).get(old);
                        if (next == null && name.equals("source_place_id")) next = -Math.abs(old);
                        if (next == null) throw invalid();
                        row.put(name, next);
                    }
                }
                Long reused = null;
                if (request.mode() == Mode.MERGE) {
                    if (table.equals("app_users")) reused = first("SELECT id FROM app_users WHERE email=?", row.get("email"));
                    if (table.equals("custom_categories") || table.equals("place_lists"))
                        reused = first("SELECT id FROM " + table + " WHERE owner_id=? AND LOWER(name)=LOWER(?)", row.get("owner_id"), row.get("name"));
                    if (table.equals("review_groups")) row.put("invite_code", UUID.randomUUID().toString());
                    if (table.equals("place_lists")) row.put("public_token", null);
                    if (oldId == null) {
                        String where = String.join(" AND ", row.keySet().stream().filter(key -> !key.equals("mode")).map(key -> key + "=?").toList());
                        Object[] values = row.entrySet().stream().filter(entry -> !entry.getKey().equals("mode")).map(Map.Entry::getValue).toArray();
                        if (table.equals("presence_settings")) { where = "user_id=?"; values = new Object[]{row.get("user_id")}; }
                        if (table.equals("list_users")) { where = "list_id=? AND user_id=?"; values = new Object[]{row.get("list_id"), row.get("user_id")}; }
                        if (db.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + where, Long.class, values) > 0) continue;
                    }
                }
                if (reused != null) { mapped.put(oldId, reused); continue; }
                String sql = "INSERT INTO " + table + "(" + String.join(",", row.keySet()) + ") VALUES (" + String.join(",", Collections.nCopies(row.size(), "?")) + ")";
                if (oldId == null) db.update(sql, row.values().toArray());
                else {
                    GeneratedKeyHolder key = new GeneratedKeyHolder();
                    db.update(connection -> {
                        var statement = connection.prepareStatement(sql, new String[]{"id"});
                        int position = 1; for (Object value : row.values()) statement.setObject(position++, value);
                        return statement;
                    }, key);
                    mapped.put(oldId, Objects.requireNonNull(key.getKey()).longValue());
                }
            }
        }
        return preview;
    }
    private Long first(String sql, Object... args) {
        List<Long> ids = db.queryForList(sql, Long.class, args); return ids.isEmpty() ? null : ids.get(0);
    }
}
