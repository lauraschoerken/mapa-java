package com.mapapersonal.service.impl;

import com.mapapersonal.model.Place;
import com.mapapersonal.repository.PlaceRepository;
import com.mapapersonal.repository.UserRepository;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.List;

@Service
@Transactional
public class PresenceService {
    public enum Mode { OFF, ASK, AUTO }
    public record Settings(@NotNull Mode mode) {}
    public record Position(@NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
                           @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude,
                           @NotNull @DecimalMin("0") @DecimalMax("15") Double accuracy) {}
    public record Checkin(Long id, Long placeId, OffsetDateTime checkedAt) {}
    private final JdbcTemplate db;
    private final UserRepository users;
    private final PlaceRepository places;
    public PresenceService(JdbcTemplate db, UserRepository users, PlaceRepository places) { this.db = db; this.users = users; this.places = places; }
    private Long owner(String email) { return users.findByEmail(email).orElseThrow().id; }
    public Settings settings(String email) {
        List<String> modes = db.queryForList("SELECT mode FROM presence_settings WHERE user_id=?", String.class, owner(email));
        return new Settings(modes.isEmpty() ? Mode.OFF : Mode.valueOf(modes.get(0)));
    }
    public void settings(String email, Settings input) {
        Long id = owner(email);
        if (db.update("UPDATE presence_settings SET mode=? WHERE user_id=?", input.mode().name(), id) == 0)
            db.update("INSERT INTO presence_settings(user_id,mode) VALUES (?,?)", id, input.mode().name());
    }
    public List<Checkin> checkins(String email) {
        return db.query("""
            SELECT c.id,c.place_id,c.checked_at FROM place_checkins c JOIN places p ON p.id=c.place_id
            WHERE p.owner_id=? ORDER BY checked_at DESC
            """, (row, index) -> new Checkin(row.getLong("id"), row.getLong("place_id"), row.getObject("checked_at", OffsetDateTime.class)), owner(email));
    }
    public Checkin register(String email, Long placeId, Position position) {
        if (settings(email).mode() == Mode.OFF) throw new ResponseStatusException(HttpStatus.CONFLICT, "Activa la detección de visitas en Ajustes");
        Place place = places.findByIdAndOwnerId(placeId, owner(email)).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado el recurso"));
        db.queryForObject("SELECT id FROM places WHERE id=? FOR UPDATE", Long.class, placeId);
        double distance = OpenStreetMapProvider.distance(position.latitude(), position.longitude(), place.latitude, place.longitude);
        if (!Double.isFinite(distance) || !Double.isFinite(position.accuracy()) || distance > 15 || distance + position.accuracy() > 20)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La ubicación no es suficientemente precisa o cercana al sitio");
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        List<Checkin> recent = db.query("SELECT id,place_id,checked_at FROM place_checkins WHERE place_id=? AND checked_at>=? ORDER BY checked_at DESC",
            (row, index) -> new Checkin(row.getLong("id"), row.getLong("place_id"), row.getObject("checked_at", OffsetDateTime.class)), placeId, now.minusHours(6));
        if (!recent.isEmpty()) return recent.get(0);
        db.update("INSERT INTO place_checkins(place_id,checked_at,accuracy) VALUES (?,?,?)", placeId, now, position.accuracy());
        place.status = Place.Status.VISITED; places.save(place);
        return db.queryForObject("SELECT id,place_id,checked_at FROM place_checkins WHERE place_id=? AND checked_at=?",
            (row, index) -> new Checkin(row.getLong("id"), row.getLong("place_id"), row.getObject("checked_at", OffsetDateTime.class)), placeId, now);
    }
}
