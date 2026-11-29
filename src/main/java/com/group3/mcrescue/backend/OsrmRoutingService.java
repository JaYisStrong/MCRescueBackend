package com.group3.mcrescue.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * Talks to a self-hosted OSRM instance (docker, port 5000) to snap the rescuer
 * to the road network and compute a real driving ETA.
 *
 * <p>Setup: {@code docker/osrm/README.md} downloads the free Geofabrik
 * Philippines extract and serves it locally, so no paid routing API is used.</p>
 *
 * <p>When OSRM is not running the service degrades gracefully to a haversine
 * straight line estimate (with a 1.25 road factor), so the app never breaks
 * because of a missing container.</p>
 */
@Service
public class OsrmRoutingService {

    private static final Logger log = LoggerFactory.getLogger(OsrmRoutingService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Average urban speed used by the fallback estimate. */
    private static final double FALLBACK_KMH = 25.0;
    /** Straight-line -> road distance correction. */
    private static final double ROAD_FACTOR = 1.25;

    private final RestTemplate rest;
    private final String baseUrl;

    public OsrmRoutingService(@Value("${mcrescue.osrm.base-url:http://127.0.0.1:5000}") String baseUrl) {
        String trimmed = baseUrl == null ? "http://127.0.0.1:5000" : baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        this.baseUrl = trimmed;

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1_500);
        factory.setReadTimeout(3_000);
        this.rest = new RestTemplate(factory);
    }

    /**
     * Driving route from the rescuer to the rider.
     *
     * @param snap when true, first try OSRM {@code /match} so a slightly
     *             off-road GPS fix is projected onto the nearest road.
     */
    public RouteResult route(double rescuerLat, double rescuerLng,
                             double riderLat, double riderLng, boolean snap) {
        RouteResult matched = null;
        if (snap) {
            matched = tryOsrm("/match/v1/driving/", rescuerLat, rescuerLng, riderLat, riderLng, true);
        }
        if (matched != null) {
            return matched;
        }
        RouteResult routed = tryOsrm("/route/v1/driving/", rescuerLat, rescuerLng, riderLat, riderLng, false);
        if (routed != null) {
            return routed;
        }
        return fallback(rescuerLat, rescuerLng, riderLat, riderLng);
    }

    private RouteResult tryOsrm(String path, double fromLat, double fromLng,
                                double toLat, double toLng, boolean match) {
        try {
            String coordinates = fromLng + "," + fromLat + ";" + toLng + "," + toLat;
            UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(baseUrl + path + coordinates)
                    .queryParam("overview", "full")
                    .queryParam("geometries", "polyline")
                    .queryParam("steps", "false")
                    .queryParam("alternatives", "false");
            if (match) {
                builder.queryParam("radiuses", "30;30")
                        .queryParam("tidy", "true");
            }

            String body = rest.getForObject(builder.build(true).toUri(), String.class);
            if (body == null || body.isBlank()) {
                return null;
            }

            JsonNode root = MAPPER.readTree(body);
            String code = root.path("code").asText("");
            JsonNode routes = root.path("routes");
            if (!"Ok".equalsIgnoreCase(code) || !routes.isArray() || routes.isEmpty()) {
                log.warn("OSRM {} returned code={} for {}", path, code, coordinates);
                return null;
            }

            JsonNode first = routes.get(0);
            double distanceKm = first.path("distance").asDouble(0.0) / 1000.0;
            double durationSeconds = first.path("duration").asDouble(0.0);
            String polyline = first.path("geometry").asText("");
            List<RouteResult.RoutePoint> geometry = decodePolyline(polyline);

            if (geometry.isEmpty()) {
                geometry.add(new RouteResult.RoutePoint(fromLat, fromLng));
                geometry.add(new RouteResult.RoutePoint(toLat, toLng));
            }

            return new RouteResult(
                    round(distanceKm, 2),
                    Math.max(1, (int) Math.ceil(durationSeconds / 60.0)),
                    geometry,
                    true,
                    match ? "osrm-match" : "osrm-route");
        } catch (Exception e) {
            log.debug("OSRM unavailable at {} ({}), using fallback estimate", baseUrl, e.getMessage());
            return null;
        }
    }

    private RouteResult fallback(double fromLat, double fromLng, double toLat, double toLng) {
        double straightKm = haversineKm(fromLat, fromLng, toLat, toLng);
        double roadKm = straightKm * ROAD_FACTOR;
        int minutes = Math.max(1, (int) Math.ceil((roadKm / FALLBACK_KMH) * 60.0));

        List<RouteResult.RoutePoint> geometry = new ArrayList<>();
        geometry.add(new RouteResult.RoutePoint(fromLat, fromLng));
        geometry.add(new RouteResult.RoutePoint(toLat, toLng));

        return new RouteResult(round(roadKm, 2), minutes, geometry, false, "fallback");
    }

    // ------------------------------------------------------------- geometry

    /**
     * Decodes a Google/OSRM encoded polyline (precision 5, the OSRM default).
     */
    static List<RouteResult.RoutePoint> decodePolyline(String encoded) {
        List<RouteResult.RoutePoint> points = new ArrayList<>();
        if (encoded == null || encoded.isEmpty()) {
            return points;
        }

        int index = 0;
        int lat = 0;
        int lng = 0;
        int length = encoded.length();

        while (index < length) {
            int[] latResult = decodeValue(encoded, index);
            if (latResult == null) {
                break;
            }
            index = latResult[1];
            lat += latResult[0];

            int[] lngResult = decodeValue(encoded, index);
            if (lngResult == null) {
                break;
            }
            index = lngResult[1];
            lng += lngResult[0];

            points.add(new RouteResult.RoutePoint(lat / 1e5, lng / 1e5));
        }
        return points;
    }

    /** Returns {decodedDelta, nextIndex} or null when the string ends. */
    private static int[] decodeValue(String encoded, int index) {
        int result = 0;
        int shift = 0;
        int current;
        int i = index;
        do {
            if (i >= encoded.length()) {
                return null;
            }
            current = encoded.charAt(i++) - 63;
            result |= (current & 0x1f) << shift;
            shift += 5;
        } while (current >= 0x20);

        int delta = ((result & 1) != 0) ? ~(result >> 1) : (result >> 1);
        return new int[]{delta, i};
    }

    private static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double earthRadiusKm = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * earthRadiusKm * Math.asin(Math.sqrt(a));
    }

    private static double round(double value, int decimals) {
        double factor = Math.pow(10, decimals);
        return Math.round(value * factor) / factor;
    }
}
