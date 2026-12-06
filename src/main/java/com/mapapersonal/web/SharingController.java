package com.mapapersonal.web;

import com.mapapersonal.service.SharingService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import static com.mapapersonal.web.ApiModels.*;

@RestController
@RequestMapping("/api")
public class SharingController {
    private final SharingService sharing;
    public SharingController(SharingService sharing) { this.sharing = sharing; }
    @GetMapping("/groups") public List<GroupView> groups(Authentication auth) { return sharing.groups(auth.getName()); }
    @PostMapping("/groups") @ResponseStatus(HttpStatus.CREATED)
    public GroupView create(Authentication auth, @Valid @RequestBody GroupInput input) { return sharing.createGroup(auth.getName(), input); }
    @PostMapping("/groups/join")
    public GroupView join(Authentication auth, @Valid @RequestBody JoinGroup input) { return sharing.joinGroup(auth.getName(), input); }
    @PostMapping("/groups/{id}/invite")
    public GroupView renew(Authentication auth, @PathVariable Long id) { return sharing.renewInvite(auth.getName(), id); }
    @DeleteMapping("/groups/{id}/membership") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(Authentication auth, @PathVariable Long id) { sharing.leaveGroup(auth.getName(), id); }
    @DeleteMapping("/groups/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication auth, @PathVariable Long id) { sharing.deleteGroup(auth.getName(), id); }
    @GetMapping("/groups/{id}/places")
    public List<GroupPlaceView> places(Authentication auth, @PathVariable Long id) { return sharing.groupPlaces(auth.getName(), id); }
    @PostMapping("/groups/{groupId}/places/{placeId}/reviews") @ResponseStatus(HttpStatus.CREATED)
    public SharedReviewView review(Authentication auth, @PathVariable Long groupId, @PathVariable Long placeId, @Valid @RequestBody ReviewInput input) {
        return sharing.addReview(auth.getName(), groupId, placeId, input);
    }
    @GetMapping("/shared") public List<SharedReviewView> shared(Authentication auth) { return sharing.shared(auth.getName()); }
    @PostMapping("/places/{placeId}/visits/{visitId}/share") @ResponseStatus(HttpStatus.CREATED)
    public SharedReviewView share(Authentication auth, @PathVariable Long placeId, @PathVariable Long visitId, @Valid @RequestBody ShareInput input) {
        return sharing.shareVisit(auth.getName(), placeId, visitId, input);
    }
    @DeleteMapping("/shared/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(Authentication auth, @PathVariable Long id) { sharing.deleteReview(auth.getName(), id); }
}
