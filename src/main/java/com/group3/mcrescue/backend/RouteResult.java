package com.group3.mcrescue.backend;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A road-snapped route between a rescuer and a rider.
 */
public class RouteResult {

    /** A coordinate on the route geometry (WGS84 / SRID 4326). */
    public static class RoutePoint {
        private final double lat;
        private final double lng;

        public RoutePoint(double lat, double lng) {
            this.lat = lat;
            this.lng = lng;
        }

        public double getLat() {
            return lat;
        }

        public double getLng() {
            return lng;
        }
    }

    private double distanceKm;
    private int durationMinutes;
    private List<RoutePoint> geometry = new ArrayList<>();
    private boolean snapped;
    private String provider = "fallback";

    public RouteResult() {
    }

    public RouteResult(double distanceKm, int durationMinutes, List<RoutePoint> geometry,
                       boolean snapped, String provider) {
        this.distanceKm = distanceKm;
        this.durationMinutes = durationMinutes;
        this.geometry = geometry;
        this.snapped = snapped;
        this.provider = provider;
    }

    public double getDistanceKm() {
        return distanceKm;
    }

    public int getDurationMinutes() {
        return durationMinutes;
    }

    public List<RoutePoint> getGeometry() {
        return geometry;
    }

    public boolean isSnapped() {
        return snapped;
    }

    public String getProvider() {
        return provider;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("distanceKm", distanceKm);
        out.put("durationMinutes", durationMinutes);
        out.put("geometry", geometry);
        out.put("snapped", snapped);
        out.put("provider", provider);
        return out;
    }
}
