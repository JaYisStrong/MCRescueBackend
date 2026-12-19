package com.group3.mcrescue.backend;

import java.util.Set;

/**
 * Central rescue-request lifecycle rules (single source of truth).
 *
 * `PENDING -> ACCEPTED -> EN_ROUTE -> COMPLETED`, with CANCELLED reachable
 * from any active state by the rider, and EXPIRED reserved for the system.
 * Terminal states (COMPLETED/CANCELLED/EXPIRED) are immutable.
 * ACCEPTED must go through the transactional accept endpoints, never PATCH.
 */
public final class RequestLifecycle {

    public static final Set<String> KNOWN_STATUSES =
            Set.of("PENDING", "ACCEPTED", "EN_ROUTE", "COMPLETED", "CANCELLED", "EXPIRED");

    private RequestLifecycle() {
    }

    public static boolean isKnownStatus(String status) {
        return status != null && KNOWN_STATUSES.contains(status.toUpperCase());
    }

    public static boolean isTerminal(String status) {
        return status != null && ("COMPLETED".equalsIgnoreCase(status)
                || "CANCELLED".equalsIgnoreCase(status)
                || "EXPIRED".equalsIgnoreCase(status));
    }

    /** Legal (from -> to) edges regardless of actor. */
    public static boolean isLegalEdge(String from, String to) {
        if (!isKnownStatus(from) || !isKnownStatus(to)) return false;
        String f = from.toUpperCase();
        String t = to.toUpperCase();
        if (isTerminal(f)) return false;
        return switch (f) {
            case "PENDING" -> t.equals("CANCELLED") || t.equals("EXPIRED");
            case "ACCEPTED" -> t.equals("EN_ROUTE") || t.equals("COMPLETED") || t.equals("CANCELLED");
            case "EN_ROUTE" -> t.equals("COMPLETED") || t.equals("CANCELLED");
            default -> false;
        };
    }

    /**
     * Actor rules, assuming the edge itself is legal:
     * rider owner may cancel; assigned rescuer may progress EN_ROUTE/COMPLETED;
     * EXPIRED is system-only and never allowed via the status endpoint.
     */
    public static boolean isActorAllowed(String to, String actorUserId,
                                         String riderId, String rescuerId) {
        if (actorUserId == null || actorUserId.isBlank() || to == null) return false;
        String t = to.toUpperCase();
        return switch (t) {
            case "CANCELLED" -> actorUserId.equals(riderId);
            case "EN_ROUTE", "COMPLETED" -> actorUserId.equals(rescuerId);
            default -> false;
        };
    }
}
