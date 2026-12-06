package com.mapapersonal.service;

import com.mapapersonal.model.*;
import java.util.List;
import static com.mapapersonal.web.ApiModels.*;

public interface AtlasService {
    List<PlaceView> places(String email);
    Place place(String email, Long id);
    PlaceView savePlace(String email, Long id, PlaceInput input);
    void deletePlace(String email, Long id);
    List<Visit> visits(String email, Long placeId);
    Visit saveVisit(String email, Long placeId, Long id, VisitInput input);
    void deleteVisit(String email, Long placeId, Long id);
    List<RouteView> routes(String email);
    RouteView saveRoute(String email, Long id, RouteInput input);
    void deleteRoute(String email, Long id);
    List<Place> routePlaces(String email, Long id);
    SavedRoute.Mode routeMode(String email, Long id);
    List<CategoryView> categories(String email);
    CategoryView saveCategory(String email, CategoryInput input);
    void deleteCategory(String email, Long id);
}
