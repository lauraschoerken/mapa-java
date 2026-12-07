package com.mapapersonal.service.impl;

import com.mapapersonal.repository.UserRepository;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

@Service
@Transactional
public class ListService {
    public static final Set<String> ICONS = Set.of("none", "pin", "heart", "star", "ban", "return", "shop", "food", "coffee", "icecream", "cinema", "nature", "hotel", "plane", "home");
    public record Input(@NotBlank @Size(max = 120) String name, @Size(max = 24) String icon) {}
    public record Share(boolean publicEnabled, @NotNull @Size(max = 100) List<@Email @NotBlank String> emails,
                        @NotNull @Size(max = 100) List<@NotNull @Positive Long> groupIds) {}
    public record View(Long id, String name, boolean owned, String publicToken, List<Long> placeIds, List<String> emails, List<Long> groupIds, String icon) {}
    public record Site(Long id, String name, String category, String categoryLabel, String address, double latitude, double longitude) {}
    public record Contents(String name, List<Site> places, String icon) {}
    private final JdbcTemplate db;
    private final UserRepository users;
    public ListService(JdbcTemplate db, UserRepository users) { this.db = db; this.users = users; }
    private Long user(String email) { return users.findByEmail(email).orElseThrow(this::missing).id; }
    private ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado el recurso"); }
    private void owned(Long id, Long userId) {
        if (db.queryForObject("SELECT COUNT(*) FROM place_lists WHERE id=? AND owner_id=?", Long.class, id, userId) != 1) throw missing();
    }
    private boolean accessible(Long id, Long userId) {
        return db.queryForObject("""
            SELECT COUNT(*) FROM place_lists l WHERE l.id=? AND (l.owner_id=?
            OR EXISTS(SELECT 1 FROM list_users u WHERE u.list_id=l.id AND u.user_id=?)
            OR EXISTS(SELECT 1 FROM list_groups g JOIN group_members m ON m.group_id=g.group_id WHERE g.list_id=l.id AND m.user_id=?))
            """, Long.class, id, userId, userId, userId) == 1;
    }
    public List<View> lists(String email) {
        Long userId = user(email);
        return db.query("SELECT id,name,owner_id,public_token,icon FROM place_lists ORDER BY LOWER(name),id", (row, index) -> {
            Long id = row.getLong("id");
            boolean owned = row.getLong("owner_id") == userId;
            return accessible(id, userId) ? new View(id, row.getString("name"), owned, owned ? row.getString("public_token") : null,
                db.queryForList("SELECT place_id FROM list_places WHERE list_id=? ORDER BY place_id", Long.class, id),
                owned ? db.queryForList("SELECT u.email FROM list_users a JOIN app_users u ON u.id=a.user_id WHERE a.list_id=?", String.class, id) : List.of(),
                owned ? db.queryForList("SELECT group_id FROM list_groups WHERE list_id=?", Long.class, id) : List.of(), row.getString("icon")) : null;
        }).stream().filter(Objects::nonNull).toList();
    }
    public Long create(String email, String name) {
        return create(email, name, null);
    }
    private String icon(String value) {
        String chosen = value == null ? "none" : value;
        if (!ICONS.contains(chosen)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Elige un icono de la lista");
        return chosen;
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
    public void share(String email, Long id, Share input) {
        Long userId = user(email); owned(id, userId);
        List<Long> recipients = input.emails().stream().map(value -> users.findByEmail(value.trim().toLowerCase(Locale.ROOT))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "El usuario debe estar registrado")).id).distinct().toList();
        for (Long groupId : input.groupIds()) {
            if (db.queryForObject("SELECT COUNT(*) FROM group_members WHERE group_id=? AND user_id=?", Long.class, groupId, userId) != 1) throw missing();
        }
        db.update("DELETE FROM list_users WHERE list_id=?", id);
        db.update("DELETE FROM list_groups WHERE list_id=?", id);
        for (Long recipient : recipients) if (!recipient.equals(userId)) db.update("INSERT INTO list_users(list_id,user_id) VALUES (?,?)", id, recipient);
        for (Long group : new LinkedHashSet<>(input.groupIds())) db.update("INSERT INTO list_groups(list_id,group_id) VALUES (?,?)", id, group);
        String token = db.queryForObject("SELECT public_token FROM place_lists WHERE id=?", String.class, id);
        db.update("UPDATE place_lists SET public_token=? WHERE id=?", input.publicEnabled() ? token == null ? UUID.randomUUID().toString() : token : null, id);
    }
    public Contents contents(String email, Long id) {
        if (!accessible(id, user(email))) throw missing();
        return contents(id);
    }
    public Contents publicContents(String token) {
        List<Long> ids = db.queryForList("SELECT id FROM place_lists WHERE public_token=?", Long.class, token);
        if (ids.isEmpty()) throw missing();
        return contents(ids.get(0));
    }
    private Contents contents(Long id) {
        return new Contents(db.queryForObject("SELECT name FROM place_lists WHERE id=?", String.class, id),
            db.query("""
                SELECT p.id,p.name,p.category,COALESCE(c.name,p.category) AS category_label,p.address,p.latitude,p.longitude
                FROM list_places lp JOIN places p ON p.id=lp.place_id LEFT JOIN custom_categories c ON c.id=p.custom_category_id
                WHERE lp.list_id=? ORDER BY p.name
                """, (row, index) -> new Site(row.getLong("id"), row.getString("name"), row.getString("category"),
                row.getString("category_label"), row.getString("address"), row.getDouble("latitude"), row.getDouble("longitude")), id),
            db.queryForObject("SELECT icon FROM place_lists WHERE id=?", String.class, id));
    }
}
