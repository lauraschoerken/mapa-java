package com.mapapersonal.web;

import com.mapapersonal.model.*;
import com.mapapersonal.service.AtlasService;
import com.mapapersonal.service.MapProvider;
import com.mapapersonal.service.SharingService;
import com.mapapersonal.service.impl.PlaceWorkflow;
import com.mapapersonal.service.impl.GoogleMapLinks;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import static com.mapapersonal.web.ApiModels.*;

@RestController
@RequestMapping("/api")
public class AtlasController {
    private final AtlasService atlas;
    private final MapProvider maps;
    private final PlaceWorkflow workflow;
    private final SharingService sharing;
    private final GoogleMapLinks links;
    private final com.mapapersonal.service.impl.AttachmentService media;
    public AtlasController(AtlasService atlas, MapProvider maps, PlaceWorkflow workflow, SharingService sharing, GoogleMapLinks links, com.mapapersonal.service.impl.AttachmentService media) {
        this.atlas = atlas; this.maps = maps; this.workflow = workflow; this.sharing = sharing; this.links = links;
        this.media = media;
    }
    @RequestMapping(value="/places/entry", method=RequestMethod.POST, consumes="multipart/form-data") @ResponseStatus(HttpStatus.CREATED)
    public PlaceView createMediaEntry(Authentication auth, @Valid @RequestPart PlaceEntry entry,
        @RequestPart(required=false) List<org.springframework.web.multipart.MultipartFile> photos, @RequestPart(required=false) List<org.springframework.web.multipart.MultipartFile> receipts) {
        return workflow.save(auth.getName(), null, entry, photos == null ? List.of() : photos, receipts == null ? List.of() : receipts);
    }
    @RequestMapping(value="/places/{id}/entry", method=RequestMethod.PUT, consumes="multipart/form-data")
    public PlaceView updateMediaEntry(Authentication auth, @PathVariable Long id, @Valid @RequestPart PlaceEntry entry,
        @RequestPart(required=false) List<org.springframework.web.multipart.MultipartFile> photos, @RequestPart(required=false) List<org.springframework.web.multipart.MultipartFile> receipts) {
        return workflow.save(auth.getName(), id, entry, photos == null ? List.of() : photos, receipts == null ? List.of() : receipts);
    }
    @PostMapping(value="/places/{placeId}/visits", consumes="multipart/form-data") @ResponseStatus(HttpStatus.CREATED)
    public VisitView createMediaVisit(Authentication auth, @PathVariable Long placeId, @Valid @RequestPart VisitInput visit,
        @RequestPart(required=false) List<org.springframework.web.multipart.MultipartFile> photos, @RequestPart(required=false) List<org.springframework.web.multipart.MultipartFile> receipts) {
        return workflow.saveVisit(auth.getName(), placeId, null, visit, photos == null ? List.of() : photos, receipts == null ? List.of() : receipts);
    }
    @PutMapping(value="/places/{placeId}/visits/{id}", consumes="multipart/form-data")
    public VisitView updateMediaVisit(Authentication auth, @PathVariable Long placeId, @PathVariable Long id, @Valid @RequestPart VisitInput visit,
        @RequestPart(required=false) List<org.springframework.web.multipart.MultipartFile> photos, @RequestPart(required=false) List<org.springframework.web.multipart.MultipartFile> receipts) {
        return workflow.saveVisit(auth.getName(), placeId, id, visit, photos == null ? List.of() : photos, receipts == null ? List.of() : receipts);
    }

    @PostMapping("/places/entry") @ResponseStatus(HttpStatus.CREATED)
    public PlaceView createEntry(Authentication auth, @Valid @RequestBody PlaceEntry input) { return workflow.save(auth.getName(), null, input); }
    @PutMapping("/places/{id}/entry")
    public PlaceView updateEntry(Authentication auth, @PathVariable Long id, @Valid @RequestBody PlaceEntry input) { return workflow.save(auth.getName(), id, input); }
    @PostMapping("/groups/{id}/places") @ResponseStatus(HttpStatus.CREATED)
    public Long addGroupPlace(Authentication auth, @PathVariable Long id, @Valid @RequestBody GroupPlaceInput input) {
        return sharing.addPlace(auth.getName(), id, input.placeId(), null);
    }
    @PostMapping("/import") @ResponseStatus(HttpStatus.CREATED)
    public ImportResult importPlaces(Authentication auth, @Valid @RequestBody ImportInput input) { return workflow.importPlaces(auth.getName(), input); }
    @PostMapping("/map-links/expand")
    public MapLinkView expandLink(@Valid @RequestBody MapLinkInput input) { return new MapLinkView(links.expand(input.url())); }

    @GetMapping("/places")
    public List<PlaceView> places(Authentication auth) { return atlas.places(auth.getName()); }
    @PostMapping("/places") @ResponseStatus(HttpStatus.CREATED)
    public PlaceView createPlace(Authentication auth, @Valid @RequestBody PlaceInput input) { return atlas.savePlace(auth.getName(), null, input); }
    @PutMapping("/places/{id}")
    public PlaceView updatePlace(Authentication auth, @PathVariable Long id, @Valid @RequestBody PlaceInput input) { return atlas.savePlace(auth.getName(), id, input); }
    @DeleteMapping("/places/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePlace(Authentication auth, @PathVariable Long id) { atlas.deletePlace(auth.getName(), id); }
    @GetMapping("/places/{placeId}/visits")
    public List<VisitView> visits(Authentication auth, @PathVariable Long placeId) { return media.views(atlas.visits(auth.getName(), placeId)); }
    @PostMapping("/places/{placeId}/visits") @ResponseStatus(HttpStatus.CREATED)
    public Visit createVisit(Authentication auth, @PathVariable Long placeId, @Valid @RequestBody VisitInput input) { return atlas.saveVisit(auth.getName(), placeId, null, input); }
    @PutMapping("/places/{placeId}/visits/{id}")
    public Visit updateVisit(Authentication auth, @PathVariable Long placeId, @PathVariable Long id, @Valid @RequestBody VisitInput input) { return atlas.saveVisit(auth.getName(), placeId, id, input); }
    @DeleteMapping("/places/{placeId}/visits/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteVisit(Authentication auth, @PathVariable Long placeId, @PathVariable Long id) { atlas.deleteVisit(auth.getName(), placeId, id); }
    @GetMapping("/routes")
    public List<RouteView> routes(Authentication auth) { return atlas.routes(auth.getName()); }
    @PostMapping("/routes") @ResponseStatus(HttpStatus.CREATED)
    public RouteView createRoute(Authentication auth, @Valid @RequestBody RouteInput input) { return atlas.saveRoute(auth.getName(), null, input); }
    @PutMapping("/routes/{id}")
    public RouteView updateRoute(Authentication auth, @PathVariable Long id, @Valid @RequestBody RouteInput input) { return atlas.saveRoute(auth.getName(), id, input); }
    @DeleteMapping("/routes/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRoute(Authentication auth, @PathVariable Long id) { atlas.deleteRoute(auth.getName(), id); }
    @PostMapping("/routes/{id}/directions")
    public Directions directions(Authentication auth, @PathVariable Long id, @Valid @RequestBody(required = false) Origin origin) {
        return maps.directions(atlas.routePlaces(auth.getName(), id), origin, atlas.routeMode(auth.getName(), id));
    }
    @GetMapping("/search")
    public List<SearchResult> search(@RequestParam String q, @RequestParam(required = false) Double latitude, @RequestParam(required = false) Double longitude) {
        if (latitude == null && longitude == null) return maps.search(q);
        if (latitude == null || longitude == null || !Double.isFinite(latitude) || !Double.isFinite(longitude)
            || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Coordenadas no válidas");
        return maps.search(q, new Origin(latitude, longitude));
    }
    @PostMapping("/reverse")
    public ReverseResult reverse(@Valid @RequestBody Origin point) { return maps.reverse(point); }
    @GetMapping("/categories")
    public List<CategoryView> categories(Authentication auth) { return atlas.categories(auth.getName()); }
    @PostMapping("/categories") @ResponseStatus(HttpStatus.CREATED)
    public CategoryView createCategory(Authentication auth, @Valid @RequestBody CategoryInput input) { return atlas.saveCategory(auth.getName(), input); }
    @DeleteMapping("/categories/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCategory(Authentication auth, @PathVariable Long id) { atlas.deleteCategory(auth.getName(), id); }
}
