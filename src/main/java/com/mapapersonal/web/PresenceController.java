package com.mapapersonal.web;

import com.mapapersonal.service.impl.PresenceService;
import com.mapapersonal.repository.RouteRepository;
import com.mapapersonal.repository.UserRepository;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;

@RestController
@RequestMapping("/api")
public class PresenceController {
    private final PresenceService presence;
    private final RouteRepository routes;
    private final UserRepository users;
    public PresenceController(PresenceService presence, RouteRepository routes, UserRepository users) { this.presence = presence; this.routes = routes; this.users = users; }
    @GetMapping("/presence/settings") public PresenceService.Settings settings(Authentication auth) { return presence.settings(auth.getName()); }
    @PutMapping("/presence/settings") @ResponseStatus(HttpStatus.NO_CONTENT) public void settings(Authentication auth, @Valid @RequestBody PresenceService.Settings settings) { presence.settings(auth.getName(), settings); }
    @GetMapping("/checkins") public List<PresenceService.Checkin> checkins(Authentication auth) { return presence.checkins(auth.getName()); }
    @PostMapping("/places/{id}/checkins") public PresenceService.Checkin register(Authentication auth, @PathVariable Long id, @Valid @RequestBody PresenceService.Position position) { return presence.register(auth.getName(), id, position); }
    @PutMapping("/routes/{id}/progress") @Transactional @ResponseStatus(HttpStatus.NO_CONTENT)
    public void progress(Authentication auth, @PathVariable Long id, @Valid @RequestBody ApiModels.RouteProgress input) {
        Long owner = users.findByEmail(auth.getName()).orElseThrow().id;
        var route = routes.findByIdAndOwnerId(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado el recurso"));
        route.completed = input.completed(); route.notes = input.notes(); routes.save(route);
    }
}
