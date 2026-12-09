package com.mapapersonal.web;

import com.mapapersonal.service.impl.InvitationService;
import com.mapapersonal.service.impl.ListService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class InvitationController {
    public record Answer(boolean accept) {}
    public record ListLink(@jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Positive Long listId) {}
    private final InvitationService invitations;
    private final ListService lists;
    public InvitationController(InvitationService invitations, ListService lists) { this.invitations = invitations; this.lists = lists; }
    @GetMapping("/invitations") public InvitationService.Inbox inbox(Authentication auth) { return invitations.inbox(auth.getName()); }
    @PostMapping("/invitations/lists/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void answerList(Authentication auth, @PathVariable Long id, @RequestBody Answer answer) { lists.respond(auth.getName(), id, answer.accept()); }
    @PostMapping("/invitations/groups/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void answerGroup(Authentication auth, @PathVariable Long id, @RequestBody Answer answer) { invitations.respond(auth.getName(), id, answer.accept()); }
    @PostMapping("/lists/{id}/members") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void inviteToList(Authentication auth, @PathVariable Long id, @Valid @RequestBody ListService.Invite input) { lists.invite(auth.getName(), id, input.email()); }
    @DeleteMapping("/lists/{id}/members/{userId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeFromList(Authentication auth, @PathVariable Long id, @PathVariable Long userId) { lists.removeMember(auth.getName(), id, userId); }
    @DeleteMapping("/lists/{id}/membership") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leaveList(Authentication auth, @PathVariable Long id) { lists.leave(auth.getName(), id); }
    @GetMapping("/groups/{id}/details") public InvitationService.GroupDetails details(Authentication auth, @PathVariable Long id) { return invitations.details(auth.getName(), id); }
    @PostMapping("/groups/{id}/invitations") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void inviteToGroup(Authentication auth, @PathVariable Long id, @Valid @RequestBody ListService.Invite input) { invitations.invite(auth.getName(), id, input.email()); }
    @DeleteMapping("/groups/{id}/invitations/{userId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelGroupInvite(Authentication auth, @PathVariable Long id, @PathVariable Long userId) { invitations.cancel(auth.getName(), id, userId); }
    @DeleteMapping("/groups/{id}/members/{userId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeGroupMember(Authentication auth, @PathVariable Long id, @PathVariable Long userId) { invitations.removeMember(auth.getName(), id, userId); }
    @PostMapping("/groups/{id}/lists") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addList(Authentication auth, @PathVariable Long id, @Valid @RequestBody ListLink input) { lists.addToGroup(auth.getName(), id, input.listId()); }
    @DeleteMapping("/groups/{id}/lists/{listId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeList(Authentication auth, @PathVariable Long id, @PathVariable Long listId) { lists.removeFromGroup(auth.getName(), id, listId); }
}
