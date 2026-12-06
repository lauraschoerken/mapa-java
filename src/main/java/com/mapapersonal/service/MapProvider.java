package com.mapapersonal.service;

import com.mapapersonal.model.Place;
import com.mapapersonal.model.SavedRoute;
import java.util.List;
import static com.mapapersonal.web.ApiModels.*;

public interface MapProvider {
    List<SearchResult> search(String query);
    default List<SearchResult> search(String query, Origin near) { return search(query); }
    ReverseResult reverse(Origin point);
    Directions directions(List<Place> stops, Origin origin, SavedRoute.Mode mode);
}
