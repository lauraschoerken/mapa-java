package com.mapapersonal.service.impl;

import com.mapapersonal.model.Place;
import com.mapapersonal.model.Visit;
import com.mapapersonal.service.AtlasService;
import com.mapapersonal.service.SharingService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.ArrayList;
import java.util.List;
import static com.mapapersonal.web.ApiModels.*;

@Service
@Transactional
public class PlaceWorkflow {
    private final AtlasService atlas;
    private final SharingService sharing;
    private final ListService lists;
    private final AttachmentService media;
    public PlaceWorkflow(AtlasService atlas, SharingService sharing, ListService lists, AttachmentService media) { this.atlas = atlas; this.sharing = sharing; this.lists = lists; this.media = media; }

    public PlaceView save(String email, Long id, PlaceEntry input) {
        return save(email, id, input, List.of(), List.of());
    }
    public PlaceView save(String email, Long id, PlaceEntry input, List<org.springframework.web.multipart.MultipartFile> photos,
                          List<org.springframework.web.multipart.MultipartFile> receipts) {
        if (input.groupPlaceId() != null && input.groupId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Elige un grupo");
        }
        PlaceView saved = atlas.savePlace(email, id, input.place());
        if (input.listIds() != null) lists.assign(email, saved.id(), input.listIds());
        Visit visit = input.visit() == null ? null : atlas.saveVisit(email, saved.id(), null, input.visit());
        if (visit == null && (!photos.isEmpty() || !receipts.isEmpty())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Añade una visita para guardar archivos");
        if (visit != null) media.add(email, saved.id(), visit.id, photos, receipts);
        if (input.groupId() != null) {
            Long target = sharing.addPlace(email, input.groupId(), saved.id(), input.groupPlaceId());
            if (visit != null) {
                sharing.shareVisit(email, saved.id(), visit.id, new ShareInput(null, input.groupId(), target, input.includeNotes(), input.includePhotos(), input.includeReceipts()));
            }
        }
        return atlas.places(email).stream().filter(place -> place.id().equals(saved.id())).findFirst().orElseThrow();
    }
    public VisitView saveVisit(String email, Long placeId, Long id, VisitInput input, List<org.springframework.web.multipart.MultipartFile> photos,
                               List<org.springframework.web.multipart.MultipartFile> receipts) {
        Visit saved = atlas.saveVisit(email, placeId, id, input);
        media.add(email, placeId, saved.id, photos, receipts);
        return media.views(List.of(saved)).get(0);
    }

    public ImportResult importPlaces(String email, ImportInput input) {
        for (PortableRoute route : input.routes()) {
            if (route.stopIndexes().stream().anyMatch(index -> index >= input.places().size())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La ruta contiene una parada que no existe en el archivo");
            }
        }
        List<Long> ids = new ArrayList<>();
        for (PortablePlace item : input.places()) {
            PlaceInput place = item.place();
            Long categoryId = null;
            if (place.category() == Place.Category.CUSTOM) {
                String name = item.customCategoryName() == null ? "" : item.customCategoryName().trim();
                if (name.isBlank()) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Elige una categoría personalizada"); }
                categoryId = atlas.categories(email).stream().filter(category -> category.name().equalsIgnoreCase(name))
                    .map(CategoryView::id).findFirst().orElseGet(() -> atlas.saveCategory(email, new CategoryInput(name)).id());
            }
            ids.add(atlas.savePlace(email, null, new PlaceInput(place.name(), place.category(), place.address(),
                place.latitude(), place.longitude(), place.status(), place.notes(), place.favorite(), place.recurrent(),
                place.addressParts(), categoryId)).id());
        }
        for (PortableRoute route : input.routes()) {
            atlas.saveRoute(email, null, new RouteInput(route.name(), route.stopIndexes().stream().map(ids::get).toList(), route.mode()));
        }
        if (input.listName() != null && !input.listName().isBlank()) {
            Long listId = lists.create(email, input.listName());
            for (Long placeId : ids) lists.add(email, listId, placeId);
        }
        return new ImportResult(ids.size(), input.routes().size());
    }
}
