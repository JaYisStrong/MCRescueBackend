package com.group3.mcrescue.backend;

/**
 * Server-authoritative fare calculation.
 *
 * Mirrors the documented tiers (also implemented client-side for previews in
 * the Android `PricingCalculator`): the server recomputes the fare from the
 * request's radius tier and the server-measured distance, so a client cannot
 * understate or inflate the amount persisted at acceptance time.
 */
public final class FareCalculator {

    private FareCalculator() {
    }

    /** Base fee + per-km rate for the narrowest tier covering {@code radiusKm}. */
    public static double[] tierForRadius(double radiusKm) {
        if (radiusKm <= 1.0) return new double[]{50.0, 10.0};
        if (radiusKm <= 3.0) return new double[]{75.0, 15.0};
        if (radiusKm <= 5.0) return new double[]{100.0, 20.0};
        return new double[]{150.0, 25.0};
    }

    /**
     * Fare for a rescue. Free responses stay free (the rescuer's own offer);
     * otherwise base + distance × per-km, rounded to the nearest peso.
     * Negative distances fall back to the tier base fee (defensive).
     */
    public static double fare(double radiusKm, double distanceKm, boolean free) {
        if (free) return 0.0;
        double[] tier = tierForRadius(radiusKm);
        if (distanceKm < 0) return tier[0];
        return Math.round(tier[0] + distanceKm * tier[1]);
    }

    public static boolean isFree(String feeType) {
        return feeType != null && feeType.equalsIgnoreCase("FREE");
    }
}
