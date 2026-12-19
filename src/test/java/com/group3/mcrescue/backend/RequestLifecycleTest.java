package com.group3.mcrescue.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestLifecycleTest {

    @Test
    void legalEdges() {
        assertTrue(RequestLifecycle.isLegalEdge("PENDING", "CANCELLED"));
        assertTrue(RequestLifecycle.isLegalEdge("ACCEPTED", "EN_ROUTE"));
        assertTrue(RequestLifecycle.isLegalEdge("ACCEPTED", "COMPLETED"));
        assertTrue(RequestLifecycle.isLegalEdge("EN_ROUTE", "COMPLETED"));
        assertTrue(RequestLifecycle.isLegalEdge("EN_ROUTE", "CANCELLED"));
    }

    @Test
    void illegalEdgesRejected() {
        // ACCEPTED must go through the transactional accept endpoints, not PATCH.
        assertFalse(RequestLifecycle.isLegalEdge("PENDING", "ACCEPTED"));
        // No backwards transitions.
        assertFalse(RequestLifecycle.isLegalEdge("EN_ROUTE", "PENDING"));
        assertFalse(RequestLifecycle.isLegalEdge("EN_ROUTE", "ACCEPTED"));
        // Terminal states are immutable.
        assertFalse(RequestLifecycle.isLegalEdge("COMPLETED", "PENDING"));
        assertFalse(RequestLifecycle.isLegalEdge("CANCELLED", "EN_ROUTE"));
        assertFalse(RequestLifecycle.isLegalEdge("EXPIRED", "COMPLETED"));
        // Unknown statuses rejected.
        assertFalse(RequestLifecycle.isLegalEdge("PENDING", "BOGUS"));
        assertFalse(RequestLifecycle.isKnownStatus("BOGUS"));
    }

    @Test
    void actorRules() {
        // Rider owner cancels; assigned rescuer progresses/completes.
        assertTrue(RequestLifecycle.isActorAllowed("CANCELLED", "rider1", "rider1", "resc1"));
        assertFalse(RequestLifecycle.isActorAllowed("CANCELLED", "resc1", "rider1", "resc1"));
        assertTrue(RequestLifecycle.isActorAllowed("EN_ROUTE", "resc1", "rider1", "resc1"));
        assertTrue(RequestLifecycle.isActorAllowed("COMPLETED", "resc1", "rider1", "resc1"));
        assertFalse(RequestLifecycle.isActorAllowed("COMPLETED", "rider1", "rider1", "resc1"));
        assertFalse(RequestLifecycle.isActorAllowed("COMPLETED", "other", "rider1", "resc1"));
        // EXPIRED is system-only via PATCH.
        assertFalse(RequestLifecycle.isActorAllowed("EXPIRED", "rider1", "rider1", "resc1"));
    }
}
