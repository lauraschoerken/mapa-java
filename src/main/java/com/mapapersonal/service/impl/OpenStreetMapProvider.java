package com.mapapersonal.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mapapersonal.model.Place;
import com.mapapersonal.model.SavedRoute;
import com.mapapersonal.service.MapProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import static com.mapapersonal.web.ApiModels.*;

@Service
public class OpenStreetMapProvider implements MapProvider {
    private static final Logger log = LoggerFactory.getLogger(OpenStreetMapProvider.class);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper mapper;
    private final String searchUrl;
    private final String routeUrl;
    private final String walkingUrl;
    private long nextWalkingRoute;
    private long nextLookup;
    private final Map<String, List<SearchResult>> cache = new LinkedHashMap<>();
    private final Map<Origin, ReverseResult> reverseCache = new LinkedHashMap<>();

    public OpenStreetMapProvider(ObjectMapper mapper, @Value("${maps.nominatim-url}") String searchUrl,
                                 @Value("${maps.osrm-url}") String routeUrl,
                                 @Value("${maps.walking-url}") String walkingUrl) {
        this.mapper = mapper; this.searchUrl = searchUrl; this.routeUrl = routeUrl; this.walkingUrl = walkingUrl;
    }
    private JsonNode get(String url) {
        return get(url, false);
    }
    private JsonNode get(String url, boolean reverse) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "MapaPersonal/1.0 (personal places planner)")
                .header("Accept-Language", "es").GET().build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (reverse && response.statusCode() == 404) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado una dirección en este punto. Puedes introducirla manualmente.");
            }
            if (response.statusCode() != 200) {
                log.warn("Map provider returned HTTP {}", response.statusCode());
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "El servicio de mapas no está disponible. Inténtalo más tarde.");
            }
            return mapper.readTree(response.body());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Consulta de mapas interrumpida");
        } catch (IOException error) {
            log.warn("Map provider connection failed", error);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo conectar con el servicio de mapas");
        }
    }
    public synchronized List<SearchResult> search(String query) {
        return searchArea(query, "");
    }
    public synchronized List<SearchResult> search(String query, Origin near) {
        if (near == null) return search(query);
        String area = "&bounded=1&viewbox=" + Math.max(-180, near.longitude() - .2) + "," + Math.min(90, near.latitude() + .15)
            + "," + Math.min(180, near.longitude() + .2) + "," + Math.max(-90, near.latitude() - .15);
        List<SearchResult> local = searchArea(query, area);
        try {
            long wait = nextLookup - System.currentTimeMillis();
            if (wait > 0 && !cache.containsKey(query.trim())) Thread.sleep(wait);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Consulta de mapas interrumpida");
        }
        List<SearchResult> all = new ArrayList<>(local);
        for (SearchResult result : search(query)) {
            if (all.stream().noneMatch(existing -> existing.latitude() == result.latitude() && existing.longitude() == result.longitude()
                && existing.name().equals(result.name()))) all.add(result);
        }
        all.sort(Comparator.comparingDouble(result -> distance(near.latitude(), near.longitude(), result.latitude(), result.longitude())));
        return List.copyOf(all);
    }
    public static double distance(double lat, double lon, double otherLat, double otherLon) {
        double a = Math.pow(Math.sin(Math.toRadians(otherLat - lat) / 2), 2)
            + Math.cos(Math.toRadians(lat)) * Math.cos(Math.toRadians(otherLat)) * Math.pow(Math.sin(Math.toRadians(otherLon - lon) / 2), 2);
        return 6371000 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0, 1 - a)));
    }
    private List<SearchResult> searchArea(String query, String area) {
        String key = query.trim() + area;
        if (query.trim().length() < 3 || query.trim().length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Escribe entre 3 y 200 caracteres");
        }
        if (cache.containsKey(key)) { return cache.get(key); }
        reserveLookup();
        JsonNode data = get(searchUrl + "/search?format=jsonv2&limit=6&addressdetails=1&extratags=1&q=" + URLEncoder.encode(query.trim(), StandardCharsets.UTF_8) + area);
        if (!data.isArray()) { throw invalidResponse(); }
        List<SearchResult> results = new ArrayList<>();
        for (JsonNode item : data) {
            try {
                String address = item.path("display_name").asText();
                double lat = Double.parseDouble(item.path("lat").asText());
                double lon = Double.parseDouble(item.path("lon").asText());
                if (!Double.isFinite(lat) || !Double.isFinite(lon) || Math.abs(lat) > 90 || Math.abs(lon) > 180) { throw invalidResponse(); }
                Bounds bounds = null;
                JsonNode box = item.path("boundingbox");
                if (!box.isMissingNode()) {
                    if (!box.isArray() || box.size() != 4) { throw invalidResponse(); }
                    double south = Double.parseDouble(box.get(0).asText()), north = Double.parseDouble(box.get(1).asText());
                    double west = Double.parseDouble(box.get(2).asText()), east = Double.parseDouble(box.get(3).asText());
                    if (!Double.isFinite(south) || !Double.isFinite(north) || !Double.isFinite(west) || !Double.isFinite(east)
                        || south < -90 || north > 90 || west < -180 || east > 180 || south > north || west > east) { throw invalidResponse(); }
                    bounds = new Bounds(south, north, west, east);
                }
                results.add(new SearchResult(item.path("name").asText(address.split(",")[0]), address, lat, lon, category(item), addressParts(item), bounds));
            } catch (NumberFormatException error) { throw invalidResponse(); }
        }
        if (cache.size() >= 100) { cache.remove(cache.keySet().iterator().next()); }
        cache.put(key, List.copyOf(results));
        return results;
    }
    private void reserveLookup() {
        if (System.currentTimeMillis() < nextLookup) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Espera un segundo antes de buscar de nuevo");
        }
        nextLookup = System.currentTimeMillis() + 1100;
    }
    public synchronized ReverseResult reverse(Origin point) {
        if (reverseCache.containsKey(point)) { return reverseCache.get(point); }
        reserveLookup();
        JsonNode data = get(searchUrl + "/reverse?format=jsonv2&zoom=18&addressdetails=1&extratags=1&lat="
            + point.latitude() + "&lon=" + point.longitude(), true);
        if (data.has("error")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No se ha encontrado una dirección en este punto. Puedes introducirla manualmente.");
        }
        if (!data.isObject() || data.path("display_name").asText().isBlank()) { throw invalidResponse(); }
        JsonNode address = data.path("address");
        String name = data.path("name").asText();
        if (name.isBlank()) {
            for (String field : List.of("amenity", "shop", "tourism", "leisure", "road", "pedestrian", "footway")) {
                if (!address.path(field).asText().isBlank()) { name = address.path(field).asText(); break; }
            }
        }
        if (name.isBlank()) { name = data.path("display_name").asText().split(",")[0]; }
        ReverseResult result = new ReverseResult(name, data.path("display_name").asText(), category(data), addressParts(data));
        if (reverseCache.size() >= 100) { reverseCache.remove(reverseCache.keySet().iterator().next()); }
        reverseCache.put(point, result);
        return result;
    }
    private String first(JsonNode node, String... fields) {
        for (String field : fields) {
            if (!node.path(field).asText().isBlank()) { return node.path(field).asText(); }
        }
        return "";
    }
    private AddressParts addressParts(JsonNode data) {
        JsonNode address = data.path("address");
        return new AddressParts(first(address, "road", "pedestrian", "footway", "path"), first(address, "house_number"),
            first(address, "suburb", "quarter", "neighbourhood"),
            first(address, "city", "town", "village", "municipality", "hamlet"),
            first(address, "state", "province", "county"), first(address, "postcode"), first(address, "country"), "");
    }
    private Place.Category category(JsonNode data) {
        String type = first(data.path("extratags"), "amenity", "shop", "tourism", "leisure");
        if (type.isBlank()) { type = data.path("type").asText(); }
        return switch (type) {
            case "bar", "pub", "biergarten" -> Place.Category.BAR;
            case "restaurant", "fast_food", "food_court" -> Place.Category.RESTAURANT;
            case "cafe" -> Place.Category.CAFE;
            case "park", "garden", "nature_reserve", "wood", "beach" -> Place.Category.NATURE;
            case "cinema" -> Place.Category.CINEMA;
            case "theatre" -> Place.Category.THEATRE;
            case "supermarket" -> Place.Category.SUPERMARKET;
            case "convenience" -> Place.Category.SHOP;
            case "hotel", "hostel", "guest_house", "motel" -> Place.Category.HOTEL;
            case "museum", "gallery", "arts_centre", "monument" -> Place.Category.CULTURE;
            default -> "shop".equals(first(data, "category", "class")) || data.path("extratags").has("shop")
                ? Place.Category.SHOP : Place.Category.OTHER;
        };
    }
    private ResponseStatusException invalidResponse() {
        log.warn("Map provider returned an invalid response");
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "El servicio de mapas devolvió una respuesta no válida");
    }
    private synchronized void reserveWalkingRoute() {
        if (System.currentTimeMillis() < nextWalkingRoute) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Espera un segundo antes de calcular otra ruta a pie");
        }
        nextWalkingRoute = System.currentTimeMillis() + 1100;
    }
    public Directions directions(List<Place> stops, Origin origin, SavedRoute.Mode mode) {
        List<String> points = new ArrayList<>();
        if (origin != null) { points.add(origin.longitude() + "," + origin.latitude()); }
        for (Place place : stops) { points.add(place.longitude + "," + place.latitude); }
        if (mode == SavedRoute.Mode.WALKING) { reserveWalkingRoute(); }
        // OSRM's graph determines the profile; FOSSGIS's pedestrian server also uses this URL path.
        String baseUrl = mode == SavedRoute.Mode.WALKING ? walkingUrl : routeUrl;
        JsonNode data = get(baseUrl + "/route/v1/driving/" + String.join(";", points) + "?overview=full&geometries=geojson&steps=true");
        if ("NoRoute".equals(data.path("code").asText())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                mode == SavedRoute.Mode.WALKING ? "No hay ruta a pie entre estas paradas" : "No hay ruta en coche entre estas paradas");
        }
        if (!"Ok".equals(data.path("code").asText()) || !data.path("routes").isArray() || data.path("routes").isEmpty()) {
            throw invalidResponse();
        }
        JsonNode route = data.path("routes").get(0);
        if (!route.path("distance").isNumber() || !route.path("duration").isNumber()
            || !route.path("geometry").path("coordinates").isArray() || !route.path("legs").isArray()) { throw invalidResponse(); }
        List<List<Double>> coordinates = new ArrayList<>();
        for (JsonNode point : route.path("geometry").path("coordinates")) {
            if (!point.isArray() || point.size() != 2 || !point.get(0).isNumber() || !point.get(1).isNumber()) { throw invalidResponse(); }
            coordinates.add(List.of(point.get(0).asDouble(), point.get(1).asDouble()));
        }
        if (coordinates.size() < 2) { throw invalidResponse(); }
        List<Step> steps = new ArrayList<>();
        for (JsonNode leg : route.path("legs")) {
            for (JsonNode step : leg.path("steps")) {
                String type = step.path("maneuver").path("type").asText();
                String modifier = step.path("maneuver").path("modifier").asText();
                String action = switch (type) {
                    case "depart" -> "Comienza";
                    case "arrive" -> "Llegas a la parada";
                    case "roundabout", "rotary" -> "Entra en la rotonda y toma la salida " + step.path("maneuver").path("exit").asInt(1);
                    case "turn", "end of road", "fork" -> "Gira";
                    case "merge" -> "Incorpórate";
                    default -> "Continúa";
                };
                String direction = switch (modifier) {
                    case "left", "slight left", "sharp left" -> " a la izquierda";
                    case "right", "slight right", "sharp right" -> " a la derecha";
                    case "uturn" -> " dando la vuelta";
                    default -> "";
                };
                String street = step.path("name").asText();
                steps.add(new Step(action + direction + (street.isBlank() ? "" : " · " + street), step.path("distance").asDouble()));
            }
        }
        return new Directions(route.path("distance").asDouble(), route.path("duration").asDouble(), coordinates, steps);
    }
}
