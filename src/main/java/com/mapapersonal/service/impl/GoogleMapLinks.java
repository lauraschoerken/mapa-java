package com.mapapersonal.service.impl;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Set;

@Service
public class GoogleMapLinks {
    private static final Logger log = LoggerFactory.getLogger(GoogleMapLinks.class);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER).build();
    public static URI validate(String value) {
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null || uri.getPort() != -1
                || host == null || !Set.of("maps.app.goo.gl", "goo.gl", "www.google.com", "google.com", "maps.google.com", "www.google.es", "google.es", "maps.google.es").contains(host.toLowerCase(java.util.Locale.ROOT))
                || !((host.equalsIgnoreCase("maps.app.goo.gl") && uri.getPath().matches("/[A-Za-z0-9]+/?"))
                    || (host.equalsIgnoreCase("goo.gl") && uri.getPath().startsWith("/maps/"))
                    || (!host.equalsIgnoreCase("goo.gl") && !host.equalsIgnoreCase("maps.app.goo.gl")
                        && (uri.getPath().equals("/maps") || uri.getPath().startsWith("/maps/") || host.equalsIgnoreCase("maps.google.com") || host.equalsIgnoreCase("maps.google.es"))))) {
                throw new IllegalArgumentException();
            }
            return uri;
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Usa un enlace HTTPS de Google Maps compatible");
        }
    }
    public String expand(String value) {
        URI uri = validate(value.trim());
        try {
            for (int i = 0; i < 5; i++) {
                if (!Set.of("maps.app.goo.gl", "goo.gl").contains(uri.getHost().toLowerCase(java.util.Locale.ROOT))) { return uri.toString(); }
                HttpResponse<Void> response = client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10))
                    .header("User-Agent", "MapaPersonal/1.0").GET().build(), HttpResponse.BodyHandlers.discarding());
                String location = response.headers().firstValue("location").orElse("");
                if (response.statusCode() < 300 || response.statusCode() >= 400 || location.isBlank()) {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "No se pudo ampliar el enlace. Pega el enlace completo de Google Maps.");
                }
                uri = validate(uri.resolve(location).toString());
            }
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "No se pudo ampliar el enlace. Pega el enlace completo de Google Maps.");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Consulta de mapas interrumpida");
        } catch (IOException error) {
            log.warn("Google Maps link expansion failed", error);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo ampliar el enlace. Pega el enlace completo de Google Maps.");
        }
    }
}
