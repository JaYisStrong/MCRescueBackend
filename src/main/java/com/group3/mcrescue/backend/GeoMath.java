package com.group3.mcrescue.backend;

/** Shared value/math helpers extracted from McRescueApiController (S7). */
public final class GeoMath {

    public static final double ROAD_FACTOR = 1.25;
    public static final double FALLBACK_KMH = 25.0;

    public static String strOf(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    public static double dblOf(Object v) {
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0;
    }

    public static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        final double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }

}
