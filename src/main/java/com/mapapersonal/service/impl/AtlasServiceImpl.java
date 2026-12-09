package com.mapapersonal.service.impl;

import com.mapapersonal.model.*;
import com.mapapersonal.repository.*;
import com.mapapersonal.service.AtlasService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import static com.mapapersonal.web.ApiModels.*;

@Service
@Transactional
public class AtlasServiceImpl implements AtlasService {
    private final UserRepository users;
    private final PlaceRepository places;
    private final VisitRepository visits;
    private final RouteRepository routes;
    private final CategoryRepository categories;
    private final org.springframework.jdbc.core.JdbcTemplate db;
    private final AttachmentService media;

    public AtlasServiceImpl(UserRepository users, PlaceRepository places, VisitRepository visits, RouteRepository routes, CategoryRepository categories, org.springframework.jdbc.core.JdbcTemplate db, AttachmentService media) {
        this.users = users; this.places = places; this.visits = visits; this.routes = routes; this.categories = categories;
        this.db = db;
        this.media = media;
    }
    private Long owner(String email) { return users.findByEmail(email).orElseThrow(this::notFound).id; }
    private ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado el recurso"); }
    public List<PlaceView> places(String email) {
        Long ownerId = owner(email);
        Map<Long, VisitRepository.RatingSummary> summaries = visits.ratingsByOwner(ownerId).stream()
            .collect(Collectors.toMap(VisitRepository.RatingSummary::getPlaceId, Function.identity()));
        Map<Long, List<String>> photos = media.placePhotos(ownerId, null, PHOTO_PREVIEWS);
        return places.findByOwnerIdOrderByIdDesc(ownerId).stream().map(place -> view(place, summaries.get(place.id), photos.getOrDefault(place.id, List.of()))).toList();
    }
    private static final int PHOTO_PREVIEWS = 8;
    private PlaceView view(Place place, VisitRepository.RatingSummary summary, List<String> photos) {
        Ratings ratings = summary == null ? new Ratings(0, null, null, null, null)
            : new Ratings(summary.getVisitCount(), summary.getOverall(), summary.getFood(), summary.getAtmosphere(), summary.getService());
        return new PlaceView(place.id, place.name, place.category, place.address, place.latitude, place.longitude,
            place.status, place.notes, place.favorite, place.recurrent, ratings,
            new AddressParts(place.street, place.streetNumber, place.district, place.city, place.region, place.postalCode, place.country, place.addressExtra),
            place.customCategoryId, place.customCategoryId == null ? null :
                categories.findByIdAndOwnerId(place.customCategoryId, place.ownerId).orElseThrow(this::notFound).name, photos);
    }
    public Place place(String email, Long id) { return places.findByIdAndOwnerId(id, owner(email)).orElseThrow(this::notFound); }

    public PlaceView savePlace(String email, Long id, PlaceInput input) {
        Place place = id == null ? new Place() : place(email, id);
        place.ownerId = owner(email);
        String previousAddress = place.address;
        place.name = input.name().trim(); place.category = input.category(); place.address = input.address().trim();
        if (input.category() == Place.Category.CUSTOM) {
            if (input.customCategoryId() == null) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Elige una categoría personalizada"); }
            place.customCategoryId = categories.findByIdAndOwnerId(input.customCategoryId(), place.ownerId).orElseThrow(this::notFound).id;
        } else { place.customCategoryId = null; }
        if (input.addressParts() != null) {
            AddressParts parts = input.addressParts();
            place.street = parts.street().trim(); place.streetNumber = parts.number().trim(); place.district = parts.district().trim();
            place.city = parts.city().trim(); place.region = parts.region().trim(); place.postalCode = parts.postalCode().trim();
            place.country = parts.country().trim(); place.addressExtra = parts.extra().trim();
            place.address = java.util.stream.Stream.of((place.street + " " + place.streetNumber).trim(),
                place.district, place.city, place.region, place.postalCode, place.country, place.addressExtra)
                .filter(value -> !value.isBlank()).collect(Collectors.joining(", "));
            if (place.address.length() > 500) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La dirección completa no puede superar 500 caracteres");
            }
        } else if (id == null || !place.address.equals(previousAddress)) {
            place.street = ""; place.streetNumber = ""; place.district = ""; place.city = ""; place.region = "";
            place.postalCode = ""; place.country = ""; place.addressExtra = place.address;
        }
        place.latitude = input.latitude(); place.longitude = input.longitude();
        if (input.status() == Place.Status.WANT_TO_GO && id != null && (!visits(email, id).isEmpty()
            || db.queryForObject("SELECT COUNT(*) FROM place_checkins WHERE place_id=?", Long.class, id) > 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Un lugar con visitas no puede estar pendiente");
        }
        place.status = input.status(); place.notes = input.notes();
        place.favorite = input.favorite(); place.recurrent = input.recurrent();
        places.save(place);
        VisitRepository.RatingSummary summary = visits.ratingsByOwner(place.ownerId).stream()
            .filter(item -> item.getPlaceId().equals(place.id)).findFirst().orElse(null);
        return view(place, summary, id == null ? List.of() : media.placePhotos(place.ownerId, place.id, PHOTO_PREVIEWS).getOrDefault(place.id, List.of()));
    }
    public void deletePlace(String email, Long id) {
        Place place = place(email, id);
        if (routes.findByOwnerIdOrderByIdDesc(place.ownerId).stream().anyMatch(route -> route.stopIds.contains(id))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Quita este lugar de tus rutas antes de eliminarlo");
        }
        media.removingPlace(id);
        visits.deleteByPlaceId(id);
        places.delete(place);
    }
    public List<Visit> visits(String email, Long placeId) {
        place(email, placeId);
        return visits.findByPlaceIdOrderByVisitedOnDescIdDesc(placeId);
    }
    public Visit saveVisit(String email, Long placeId, Long id, VisitInput input) {
        Place place = place(email, placeId);
        Visit visit = id == null ? new Visit() : visits.findByIdAndPlaceId(id, placeId).orElseThrow(this::notFound);
        visit.placeId = placeId; visit.visitedOn = input.visitedOn(); visit.rating = input.rating();
        visit.foodRating = input.foodRating(); visit.atmosphereRating = input.atmosphereRating(); visit.serviceRating = input.serviceRating();
        visit.companions = input.companions(); visit.notes = input.notes(); visit.cost = input.cost();
        visit.wouldReturn = input.wouldReturn();
        place.status = Place.Status.VISITED;
        places.save(place);
        return visits.save(visit);
    }
    public void deleteVisit(String email, Long placeId, Long id) {
        place(email, placeId);
        media.removingVisit(id);
        visits.delete(visits.findByIdAndPlaceId(id, placeId).orElseThrow(this::notFound));
    }
    private SavedRoute route(String email, Long id) { return routes.findByIdAndOwnerId(id, owner(email)).orElseThrow(this::notFound); }
    private RouteView view(SavedRoute route) { return new RouteView(route.id, route.name, List.copyOf(route.stopIds), route.mode, route.completed, route.notes); }
    public List<RouteView> routes(String email) { return routes.findByOwnerIdOrderByIdDesc(owner(email)).stream().map(this::view).toList(); }
    public RouteView saveRoute(String email, Long id, RouteInput input) {
        for (Long stopId : input.stopIds()) { place(email, stopId); }
        for (int i = 1; i < input.stopIds().size(); i++) {
            if (input.stopIds().get(i).equals(input.stopIds().get(i - 1))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dos paradas consecutivas no pueden ser iguales");
            }
        }
        SavedRoute route = id == null ? new SavedRoute() : route(email, id);
        route.ownerId = owner(email); route.name = input.name().trim(); route.stopIds = new ArrayList<>(input.stopIds());
        if (input.mode() != null) { route.mode = input.mode(); }
        return view(routes.save(route));
    }
    public void deleteRoute(String email, Long id) { routes.delete(route(email, id)); }
    public List<Place> routePlaces(String email, Long id) {
        return route(email, id).stopIds.stream().map(stopId -> place(email, stopId)).toList();
    }
    public SavedRoute.Mode routeMode(String email, Long id) { return route(email, id).mode; }
    public List<CategoryView> categories(String email) {
        return categories.findByOwnerIdOrderByNameAsc(owner(email)).stream().map(item -> new CategoryView(item.id, item.name)).toList();
    }
    public CategoryView saveCategory(String email, CategoryInput input) {
        Long ownerId = owner(email);
        if (categories.existsByOwnerIdAndNameIgnoreCase(ownerId, input.name().trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya tienes una categoría con ese nombre");
        }
        CustomCategory category = new CustomCategory(); category.ownerId = ownerId; category.name = input.name().trim();
        categories.save(category);
        return new CategoryView(category.id, category.name);
    }
    public void deleteCategory(String email, Long id) {
        CustomCategory category = categories.findByIdAndOwnerId(id, owner(email)).orElseThrow(this::notFound);
        if (places.existsByCustomCategoryId(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cambia la categoría de los lugares que la usan antes de eliminarla");
        }
        categories.delete(category);
    }
}
