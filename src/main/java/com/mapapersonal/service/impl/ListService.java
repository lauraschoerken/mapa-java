package com.mapapersonal.service.impl;

import com.mapapersonal.repository.UserRepository;
import com.mapapersonal.web.ApiModels.AttachmentView;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.util.*;

@Service
@Transactional
public class ListService {
    public static final Set<String> ICONS = Set.of("none", "pin", "heart", "star", "ban", "return", "shop", "food", "coffee", "icecream", "cinema", "nature", "hotel", "plane", "home");
    public record Input(@NotBlank @Size(max = 120) String name, @Size(max = 24) String icon) {}
    public record Share(boolean publicEnabled, @NotNull @Size(max = 100) List<@Email @NotBlank String> emails,
                        @NotNull @Size(max = 100) List<@NotNull @Positive Long> groupIds) {}
    public record Invite(@NotBlank @Email @Size(max = 254) String email) {}
    public record Member(Long userId, String email, String name, String state) {}
    public record View(Long id, String name, boolean owned, String publicToken, List<Long> placeIds, List<String> emails, List<Long> groupIds,
                       String icon, String ownerName, List<Member> members, String access) {}
    public record SiteReview(LocalDate visitedOn, int rating, Integer foodRating, Integer atmosphereRating, Integer serviceRating,
                             String notes, boolean wouldReturn, List<AttachmentView> photos) {}
    public record Site(Long id, String name, String category, String categoryLabel, String address, double latitude, double longitude,
                       Double rating, List<String> photos, List<SiteReview> reviews) {}
    public record Contents(String name, List<Site> places, String icon, String ownerName) {}
    public record Invitation(Long id, String name, String icon, String ownerName, long placeCount) {}
    public record GroupList(Long id, String name, String icon, String ownerName, long placeCount, boolean owned) {}
    private static final String ACCESS = """
         (l.owner_id=? OR EXISTS(SELECT 1 FROM list_users u WHERE u.list_id=l.id AND u.user_id=? AND u.state='ACCEPTED')
        OR EXISTS(SELECT 1 FROM list_groups g JOIN group_members m ON m.group_id=g.group_id WHERE g.list_id=l.id AND m.user_id=?))
        """;
    private final JdbcTemplate db;
    private final UserRepository users;
    private final AttachmentService media;
    public ListService(JdbcTemplate db, UserRepository users, AttachmentService media) { this.db = db; this.users = users; this.media = media; }
    private Long user(String email) { return users.findByEmail(email).orElseThrow(this::missing).id; }
    private ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado el recurso"); }
    private void owned(Long id, Long userId) {
        if (db.queryForObject("SELECT COUNT(*) FROM place_lists WHERE id=? AND owner_id=?", Long.class, id, userId) != 1) throw missing();
    }
    private boolean accessible(Long id, Long userId) {
        return db.queryForObject("SELECT COUNT(*) FROM place_lists l WHERE l.id=? AND " + ACCESS, Long.class, id, userId, userId, userId) == 1;
    }
    private void member(Long groupId, Long userId) {
        if (db.queryForObject("SELECT COUNT(*) FROM group_members WHERE group_id=? AND user_id=?", Long.class, groupId, userId) != 1) throw missing();
    }
    /** Preset key or a short emoji chosen by the user. */
    public static boolean validIcon(Object value) {
        if (!(value instanceof String text)) return false;
        if (ICONS.contains(text)) return true;
        if (text.isEmpty() || text.length() > 16 || text.codePointCount(0, text.length()) > 8) return false;
        boolean symbol = false;
        for (int point : text.codePoints().toArray()) {
            if (point < 0x80 || Character.isLetterOrDigit(point) || Character.isWhitespace(point) || Character.isISOControl(point)) return false;
            if (point >= 0x2100) symbol = true;
        }
        return symbol;
    }
    private String icon(String value) {
        String chosen = value == null || value.isBlank() ? "none" : value.strip();
        if (!validIcon(chosen)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Elige un icono o un emoji para la lista");
        return chosen;
    }
    public List<View> lists(String email) {
        Long userId = user(email);
        return db.query("""
            SELECT l.id,l.name,l.owner_id,l.public_token,l.icon,o.display_name AS owner_name,
            EXISTS(SELECT 1 FROM list_users u WHERE u.list_id=l.id AND u.user_id=? AND u.state='ACCEPTED') AS is_direct
            FROM place_lists l JOIN app_users o ON o.id=l.owner_id WHERE""" + ACCESS + " ORDER BY LOWER(l.name),l.id", (row, index) -> {
            Long id = row.getLong("id");
            boolean owned = row.getLong("owner_id") == userId;
            List<Member> members = owned ? db.query("""
                SELECT u.id,u.email,u.display_name,a.state FROM list_users a JOIN app_users u ON u.id=a.user_id
                WHERE a.list_id=? ORDER BY a.state, LOWER(u.display_name)
                """, (member, ignored) -> new Member(member.getLong(1), member.getString(2), member.getString(3), member.getString(4)), id) : List.of();
            return new View(id, row.getString("name"), owned, owned ? row.getString("public_token") : null,
                db.queryForList("SELECT place_id FROM list_places WHERE list_id=? ORDER BY place_id", Long.class, id),
                members.stream().map(Member::email).toList(),
                owned ? db.queryForList("SELECT group_id FROM list_groups WHERE list_id=?", Long.class, id) : List.of(), row.getString("icon"),
                row.getString("owner_name"), members, owned ? "OWNER" : row.getBoolean("is_direct") ? "DIRECT" : "GROUP");
        }, userId, userId, userId, userId);
    }
    public Long create(String email, String name) {
        return create(email, name, null);
    }
    public Long create(String email, String name, String icon) {
        String chosen = icon(icon);
        Long userId = user(email);
        String trimmed = name.trim();
        if (trimmed.isBlank() || trimmed.length() > 120) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Revisa el nombre de la lista");
        List<Long> existing = db.queryForList("SELECT id FROM place_lists WHERE owner_id=? AND LOWER(name)=LOWER(?)", Long.class, userId, trimmed);
        if (!existing.isEmpty()) return existing.get(0);
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        db.update(connection -> {
            var statement = connection.prepareStatement("INSERT INTO place_lists(owner_id,name,icon) VALUES (?,?,?)", new String[]{"id"});
            statement.setLong(1, userId); statement.setString(2, trimmed); statement.setString(3, chosen); return statement;
        }, key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }
    public void assign(String email, Long placeId, List<Long> listIds) {
        Long userId = user(email);
        if (db.queryForObject("SELECT COUNT(*) FROM places WHERE id=? AND owner_id=?", Long.class, placeId, userId) != 1) throw missing();
        for (Long id : listIds) owned(id, userId);
        db.update("DELETE FROM list_places WHERE place_id=?", placeId);
        for (Long id : new LinkedHashSet<>(listIds)) db.update("INSERT INTO list_places(list_id,place_id) VALUES (?,?)", id, placeId);
    }
    public void add(String email, Long listId, Long placeId) {
        owned(listId, user(email));
        List<Long> ids = new ArrayList<>(db.queryForList("SELECT list_id FROM list_places WHERE place_id=?", Long.class, placeId));
        if (!ids.contains(listId)) ids.add(listId);
        assign(email, placeId, ids);
    }
    public void remove(String email, Long listId, Long placeId) {
        owned(listId, user(email)); db.update("DELETE FROM list_places WHERE list_id=? AND place_id=?", listId, placeId);
    }
    public void delete(String email, Long id) { owned(id, user(email)); db.update("DELETE FROM place_lists WHERE id=?", id); }
    public void rename(String email, Long id, String name) {
        rename(email, id, name, null);
    }
    public void rename(String email, Long id, String name, String icon) {
        owned(id, user(email));
        if (name.trim().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Revisa el nombre de la lista");
        if (db.queryForObject("SELECT COUNT(*) FROM place_lists WHERE owner_id=? AND LOWER(name)=LOWER(?) AND id<>?", Long.class, user(email), name.trim(), id) > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya tienes una lista con ese nombre");
        db.update("UPDATE place_lists SET name=? WHERE id=?", name.trim(), id);
        if (icon != null) db.update("UPDATE place_lists SET icon=? WHERE id=?", icon(icon), id);
    }
    private Long registered(String email) {
        return users.findByEmail(email.trim().toLowerCase(Locale.ROOT))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No hay un usuario registrado con ese correo")).id;
    }
    /** Replaces the access list. New people receive a pending invitation; people who already accepted keep their access. */
    public void share(String email, Long id, Share input) {
        Long userId = user(email); owned(id, userId);
        Set<Long> recipients = new LinkedHashSet<>(input.emails().stream().map(this::registered).toList());
        recipients.remove(userId);
        for (Long groupId : input.groupIds()) member(groupId, userId);
        List<Long> current = db.queryForList("SELECT user_id FROM list_users WHERE list_id=?", Long.class, id);
        for (Long existing : current) if (!recipients.contains(existing)) db.update("DELETE FROM list_users WHERE list_id=? AND user_id=?", id, existing);
        for (Long recipient : recipients) if (!current.contains(recipient)) db.update("INSERT INTO list_users(list_id,user_id,state) VALUES (?,?,'PENDING')", id, recipient);
        db.update("DELETE FROM list_groups WHERE list_id=?", id);
        for (Long group : new LinkedHashSet<>(input.groupIds())) db.update("INSERT INTO list_groups(list_id,group_id) VALUES (?,?)", id, group);
        String token = db.queryForObject("SELECT public_token FROM place_lists WHERE id=?", String.class, id);
        db.update("UPDATE place_lists SET public_token=? WHERE id=?", input.publicEnabled() ? token == null ? UUID.randomUUID().toString() : token : null, id);
    }
    public void invite(String email, Long id, String invitee) {
        Long userId = user(email); owned(id, userId);
        Long recipient = registered(invitee);
        if (recipient.equals(userId)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Elige otro usuario para compartir");
        if (db.queryForObject("SELECT COUNT(*) FROM list_users WHERE list_id=? AND user_id=?", Long.class, id, recipient) > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esa persona ya está invitada");
        db.update("INSERT INTO list_users(list_id,user_id,state) VALUES (?,?,'PENDING')", id, recipient);
    }
    public void removeMember(String email, Long id, Long memberId) {
        owned(id, user(email));
        if (db.update("DELETE FROM list_users WHERE list_id=? AND user_id=?", id, memberId) != 1) throw missing();
    }
    public List<Invitation> invitations(String email) {
        return db.query("""
            SELECT l.id,l.name,l.icon,o.display_name,(SELECT COUNT(*) FROM list_places p WHERE p.list_id=l.id) AS places
            FROM list_users a JOIN place_lists l ON l.id=a.list_id JOIN app_users o ON o.id=l.owner_id
            WHERE a.user_id=? AND a.state='PENDING' ORDER BY LOWER(l.name)
            """, (row, index) -> new Invitation(row.getLong(1), row.getString(2), row.getString(3), row.getString(4), row.getLong(5)), user(email));
    }
    public void respond(String email, Long id, boolean accept) {
        Long userId = user(email);
        int changed = accept ? db.update("UPDATE list_users SET state='ACCEPTED' WHERE list_id=? AND user_id=? AND state='PENDING'", id, userId)
            : db.update("DELETE FROM list_users WHERE list_id=? AND user_id=? AND state='PENDING'", id, userId);
        if (changed != 1) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "La invitación ya no está disponible");
    }
    public void leave(String email, Long id) {
        if (db.update("DELETE FROM list_users WHERE list_id=? AND user_id=? AND state='ACCEPTED'", id, user(email)) != 1) throw missing();
    }
    public List<GroupList> groupLists(String email, Long groupId) {
        Long userId = user(email); member(groupId, userId);
        return db.query("""
            SELECT l.id,l.name,l.icon,o.display_name,(SELECT COUNT(*) FROM list_places p WHERE p.list_id=l.id),l.owner_id
            FROM list_groups g JOIN place_lists l ON l.id=g.list_id JOIN app_users o ON o.id=l.owner_id
            WHERE g.group_id=? ORDER BY LOWER(l.name)
            """, (row, index) -> new GroupList(row.getLong(1), row.getString(2), row.getString(3), row.getString(4), row.getLong(5),
            row.getLong(6) == userId), groupId);
    }
    public void addToGroup(String email, Long groupId, Long listId) {
        Long userId = user(email); member(groupId, userId); owned(listId, userId);
        if (db.queryForObject("SELECT COUNT(*) FROM list_groups WHERE list_id=? AND group_id=?", Long.class, listId, groupId) == 0)
            db.update("INSERT INTO list_groups(list_id,group_id) VALUES (?,?)", listId, groupId);
    }
    public void removeFromGroup(String email, Long groupId, Long listId) {
        Long userId = user(email); member(groupId, userId);
        boolean allowed = db.queryForObject("""
            SELECT COUNT(*) FROM place_lists l, review_groups g WHERE l.id=? AND g.id=? AND (l.owner_id=? OR g.owner_id=?)
            """, Long.class, listId, groupId, userId, userId) == 1;
        if (!allowed || db.update("DELETE FROM list_groups WHERE list_id=? AND group_id=?", listId, groupId) != 1) throw missing();
    }
    public Contents contents(String email, Long id) {
        if (!accessible(id, user(email))) throw missing();
        return contents(id, true);
    }
    public Contents publicContents(String token) {
        List<Long> ids = db.queryForList("SELECT id FROM place_lists WHERE public_token=?", Long.class, token);
        if (ids.isEmpty()) throw missing();
        return contents(ids.get(0), false);
    }
    private record Row(Long id, String name, String category, String label, String address, double latitude, double longitude) {}
    private record VisitRow(Long id, LocalDate visitedOn, int rating, Integer food, Integer atmosphere, Integer service, String notes, boolean wouldReturn) {}
    private static Integer number(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        int value = row.getInt(column); return row.wasNull() ? null : value;
    }
    /** Members see the owner's ratings, experience and photos; receipts, companions, cost and private notes stay private. */
    private Contents contents(Long id, boolean withReviews) {
        var list = db.queryForMap("SELECT l.name,l.icon,u.display_name FROM place_lists l JOIN app_users u ON u.id=l.owner_id WHERE l.id=?", id);
        List<Row> rows = db.query("""
            SELECT p.id,p.name,p.category,COALESCE(c.name,p.category) AS category_label,p.address,p.latitude,p.longitude
            FROM list_places lp JOIN places p ON p.id=lp.place_id LEFT JOIN custom_categories c ON c.id=p.custom_category_id
            WHERE lp.list_id=? ORDER BY LOWER(p.name)
            """, (row, index) -> new Row(row.getLong("id"), row.getString("name"), row.getString("category"),
            row.getString("category_label"), row.getString("address"), row.getDouble("latitude"), row.getDouble("longitude")), id);
        Map<Long, List<VisitRow>> visits = new HashMap<>();
        Map<Long, List<AttachmentView>> photos = Map.of();
        if (withReviews && !rows.isEmpty()) {
            db.query("SELECT * FROM visits WHERE place_id IN (" + String.join(",", Collections.nCopies(rows.size(), "?")) + ") ORDER BY visited_on DESC, id DESC",
                (org.springframework.jdbc.core.RowCallbackHandler) row -> visits.computeIfAbsent(row.getLong("place_id"), ignored -> new ArrayList<>()).add(
                    new VisitRow(row.getLong("id"), row.getObject("visited_on", LocalDate.class), row.getInt("rating"),
                        number(row, "food_rating"), number(row, "atmosphere_rating"), number(row, "service_rating"), row.getString("notes"), row.getBoolean("would_return"))),
                rows.stream().map(Row::id).toArray());
            photos = media.visitPhotos(visits.values().stream().flatMap(List::stream).map(VisitRow::id).toList());
        }
        Map<Long, List<AttachmentView>> found = photos;
        List<Site> sites = rows.stream().map(row -> {
            List<VisitRow> items = visits.getOrDefault(row.id(), List.of());
            List<SiteReview> reviews = items.stream().map(visit -> new SiteReview(visit.visitedOn(), visit.rating(), visit.food(), visit.atmosphere(),
                visit.service(), visit.notes(), visit.wouldReturn(), found.getOrDefault(visit.id(), List.of()))).toList();
            Double rating = items.isEmpty() ? null : items.stream().mapToInt(VisitRow::rating).average().orElseThrow();
            return new Site(row.id(), row.name(), row.category(), row.label(), row.address(), row.latitude(), row.longitude(), rating,
                reviews.stream().flatMap(review -> review.photos().stream()).map(AttachmentView::url).limit(8).toList(), reviews);
        }).toList();
        return new Contents((String) list.get("name"), sites, (String) list.get("icon"), withReviews ? (String) list.get("display_name") : null);
    }
}
