package com.mapapersonal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mapapersonal.model.Place;
import com.mapapersonal.model.SavedRoute;
import com.mapapersonal.service.impl.OpenStreetMapProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static com.mapapersonal.web.ApiModels.*;

class MapProviderTest {
    HttpServer server;
    OpenStreetMapProvider provider;
    AtomicReference<String> body = new AtomicReference<>("");
    AtomicReference<String> path = new AtomicReference<>("");
    AtomicReference<String> firstPath = new AtomicReference<>("");
    AtomicInteger requests = new AtomicInteger();
    AtomicInteger responseStatus = new AtomicInteger(200);

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if (requests.incrementAndGet() == 1) firstPath.set(exchange.getRequestURI().toString());
            path.set(exchange.getRequestURI().toString());
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(responseStatus.get(), bytes.length);
            exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        provider = new OpenStreetMapProvider(new ObjectMapper(), url, url, url + "/foot");
    }
    @AfterEach void stop() { server.stop(0); }

    @Test
    void nearbySearchRequestsLocalAreaThenIncludesAndSortsWiderMatches() throws Exception {
        body.set("""
            [{"name":"Lejos","display_name":"Lejos","lat":"40.4","lon":"-3.7"},
             {"name":"As Cancelas","display_name":"Santiago","lat":"42.88","lon":"-8.54"}]
            """);
        var result = provider.search("As Cancelas", new Origin(42.88, -8.54));
        assertThat(result).hasSize(2);
        assertThat(result.get(0).name()).isEqualTo("As Cancelas");
        assertThat(result.get(1).name()).isEqualTo("Lejos");
        assertThat(requests.get()).isEqualTo(2);
        assertThat(firstPath.get()).contains("bounded=1", "viewbox=");
        assertThat(path.get()).doesNotContain("bounded=1");
        provider.search("As Cancelas", new Origin(42.88, -8.54));
        assertThat(requests.get()).isEqualTo(2);
        Thread.sleep(1100);
        provider.search("As Cancelas", new Origin(40.4, -3.7));
        assertThat(requests.get()).isEqualTo(3);
    }
    @Test
    void searchReturnsCityBoundsAndRejectsUnsafeMapLinks() {
        body.set("""
            [{"name":"Madrid","display_name":"Madrid, España","lat":"40.4","lon":"-3.7",
            "boundingbox":["40.3","40.6","-3.9","-3.5"]}]
            """);
        assertThat(provider.search("Madrid").get(0).bounds()).isEqualTo(new Bounds(40.3, 40.6, -3.9, -3.5));
        assertThat(com.mapapersonal.service.impl.GoogleMapLinks.validate("https://maps.app.goo.gl/Abc123").getHost()).isEqualTo("maps.app.goo.gl");
        assertThat(com.mapapersonal.service.impl.GoogleMapLinks.validate("https://www.google.es/maps/place/Madrid").getHost()).isEqualTo("www.google.es");
        for (String link : List.of("http://www.google.com/maps", "https://127.0.0.1/maps", "https://www.google.com.evil.test/maps",
            "https://user@www.google.com/maps", "https://www.google.com:8082/maps", "https://www.google.com/not-maps")) {
            assertThatThrownBy(() -> com.mapapersonal.service.impl.GoogleMapLinks.validate(link)).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }
    @Test
    void searchCachesAndEnforcesOneRequestPerSecond() {
        body.set("[{\"name\":\"Café\",\"display_name\":\"Café, Madrid\",\"lat\":\"40.4\",\"lon\":\"-3.7\"}]");
        assertThat(provider.search("Madrid")).hasSize(1);
        assertThat(provider.search("Madrid").get(0).longitude()).isEqualTo(-3.7);
        assertThat(requests.get()).isEqualTo(1);
        assertThatThrownBy(() -> provider.search("Barcelona")).isInstanceOfSatisfying(ResponseStatusException.class,
            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }
    @Test
    void directionsUseLongitudeLatitudeOriginAndTranslateSteps() {
        body.set("""
            {"code":"Ok","routes":[{"distance":1000,"duration":120,
            "geometry":{"coordinates":[[-3.7,40.4],[-3.6,40.5]]},
            "legs":[{"steps":[{"name":"Gran Vía","distance":50,"maneuver":{"type":"turn","modifier":"right"}}]}]}]}
            """);
        Place first = new Place(); first.latitude = 40.4; first.longitude = -3.7;
        Place second = new Place(); second.latitude = 40.5; second.longitude = -3.6;
        Directions directions = provider.directions(List.of(first, second), new Origin(40.3, -3.8), SavedRoute.Mode.DRIVING);
        assertThat(path.get()).contains("/driving/-3.8,40.3;-3.7,40.4;-3.6,40.5");
        assertThat(directions.coordinates().get(0)).containsExactly(-3.7, 40.4);
        assertThat(directions.steps().get(0).instruction()).isEqualTo("Gira a la derecha · Gran Vía");
    }
    @Test
    void noRouteAndMalformedProviderResponsesAreExplicitErrors() {
        Place first = new Place(); Place second = new Place();
        body.set("{\"code\":\"NoRoute\"}");
        assertThatThrownBy(() -> provider.directions(List.of(first, second), null, SavedRoute.Mode.DRIVING))
            .isInstanceOfSatisfying(ResponseStatusException.class, error ->
                assertThat(error.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        body.set("{\"code\":\"Ok\",\"routes\":[{\"distance\":3,\"duration\":2,\"geometry\":{\"coordinates\":[]},\"legs\":[]}]}");
        assertThatThrownBy(() -> provider.directions(List.of(first, second), null, SavedRoute.Mode.DRIVING))
            .isInstanceOfSatisfying(ResponseStatusException.class, error ->
                assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }
    @Test
    void reverseFindsPoiAndSharesSearchQuotaAndCache() {
        body.set("""
            {"name":"Café del mapa","type":"cafe","display_name":"Café del mapa, Calle Mayor, Madrid",
            "address":{"road":"Calle Mayor","amenity":"Café del mapa"}}
            """);
        Origin point = new Origin(40.4, -3.7);
        ReverseResult result = provider.reverse(point);
        assertThat(result.name()).isEqualTo("Café del mapa");
        assertThat(result.category()).isEqualTo(Place.Category.CAFE);
        assertThat(path.get()).contains("/reverse?", "lat=40.4", "lon=-3.7", "zoom=18");
        assertThat(provider.reverse(point)).isEqualTo(result);
        assertThat(requests.get()).isEqualTo(1);
        assertThatThrownBy(() -> provider.search("Madrid"))
            .isInstanceOfSatisfying(ResponseStatusException.class, error ->
                assertThat(error.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }
    @Test
    void reverseUsesStreetWhenPoiIsUnnamed() {
        body.set("{\"type\":\"residential\",\"display_name\":\"Calle Mayor, Madrid\",\"address\":{\"road\":\"Calle Mayor\"}}");
        ReverseResult result = provider.reverse(new Origin(40.4, -3.7));
        assertThat(result.name()).isEqualTo("Calle Mayor");
        assertThat(result.category()).isEqualTo(Place.Category.OTHER);
    }
    @Test
    void reverseReportsNoCoverageWithoutInventingPlace() {
        responseStatus.set(404);
        body.set("{\"error\":\"Unable to geocode\"}");
        assertThatThrownBy(() -> provider.reverse(new Origin(0.0, 0.0)))
            .isInstanceOfSatisfying(ResponseStatusException.class, error ->
                assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }
    @ParameterizedTest
    @CsvSource({"supermarket,shop,SUPERMARKET", "cinema,amenity,CINEMA", "theatre,amenity,THEATRE", "greengrocer,shop,SHOP", "restaurant,amenity,RESTAURANT"})
    void identifiesSpecificCategoriesAndStructuredAddress(String type, String osmClass, Place.Category expected) {
        body.set("""
            {"name":"Negocio","type":"%s","category":"%s","display_name":"Negocio, Calle Mayor 10, Santiago",
            "address":{"road":"Calle Mayor","house_number":"10","suburb":"Centro","city":"Santiago de Compostela",
            "state":"Galicia","postcode":"15703","country":"España"}}
            """.formatted(type, osmClass));
        ReverseResult result = provider.reverse(new Origin(42.88, -8.54));
        assertThat(result.category()).isEqualTo(expected);
        assertThat(result.addressParts().city()).isEqualTo("Santiago de Compostela");
        assertThat(result.addressParts().postalCode()).isEqualTo("15703");
        assertThat(result.addressParts().street()).isEqualTo("Calle Mayor");
        assertThat(result.addressParts().number()).isEqualTo("10");
    }
    @Test
    void walkingUsesSeparatePedestrianGraphAndThrottlesWithoutChangingDriving() {
        body.set("""
            {"code":"Ok","routes":[{"distance":700,"duration":504,"geometry":{"coordinates":[[-3.7,40.4],[-3.6,40.5]]},
            "legs":[{"steps":[{"name":"Pasaje peatonal","distance":700,"maneuver":{"type":"depart"}}]}]}]}
            """);
        Place first = new Place(); first.latitude = 40.4; first.longitude = -3.7;
        Place second = new Place(); second.latitude = 40.5; second.longitude = -3.6;
        Directions walking = provider.directions(List.of(first, second), null, SavedRoute.Mode.WALKING);
        assertThat(path.get()).startsWith("/foot/route/v1/driving/");
        assertThat(walking.duration()).isEqualTo(504);
        assertThatThrownBy(() -> provider.directions(List.of(first, second), null, SavedRoute.Mode.WALKING))
            .isInstanceOfSatisfying(ResponseStatusException.class, error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        provider.directions(List.of(first, second), null, SavedRoute.Mode.DRIVING);
        assertThat(path.get()).startsWith("/route/v1/driving/");
    }
}
