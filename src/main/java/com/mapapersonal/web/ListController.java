package com.mapapersonal.web;

import com.mapapersonal.service.impl.ListService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api")
public class ListController {
    private final ListService lists;
    public ListController(ListService lists) { this.lists = lists; }
    @GetMapping("/lists") public List<ListService.View> lists(Authentication auth) { return lists.lists(auth.getName()); }
    @PostMapping("/lists") public Long create(Authentication auth, @Valid @RequestBody ListService.Input input) { return lists.create(auth.getName(), input.name(), input.icon()); }
    @PutMapping("/lists/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void rename(Authentication auth, @PathVariable Long id, @Valid @RequestBody ListService.Input input) { lists.rename(auth.getName(), id, input.name(), input.icon()); }
    @DeleteMapping("/lists/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(Authentication auth, @PathVariable Long id) { lists.delete(auth.getName(), id); }
    @GetMapping("/lists/{id}") public ListService.Contents contents(Authentication auth, @PathVariable Long id) { return lists.contents(auth.getName(), id); }
    @PutMapping("/lists/{id}/sharing") @ResponseStatus(HttpStatus.NO_CONTENT) public void share(Authentication auth, @PathVariable Long id, @Valid @RequestBody ListService.Share input) { lists.share(auth.getName(), id, input); }
    @PostMapping("/lists/{id}/places") @ResponseStatus(HttpStatus.NO_CONTENT) public void add(Authentication auth, @PathVariable Long id, @Valid @RequestBody ApiModels.GroupPlaceInput input) { lists.add(auth.getName(), id, input.placeId()); }
    @DeleteMapping("/lists/{id}/places/{placeId}") @ResponseStatus(HttpStatus.NO_CONTENT) public void remove(Authentication auth, @PathVariable Long id, @PathVariable Long placeId) { lists.remove(auth.getName(), id, placeId); }
    @GetMapping("/public/lists/{token}") public ListService.Contents publicList(@PathVariable String token) { return lists.publicContents(token); }
}
