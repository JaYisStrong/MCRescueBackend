package com.group3.mcrescue.backend;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Real-time rescuer tracking.
 *
 * <p>Flow:</p>
 * <ol>
 *   <li>The rescuer device (foreground service) sends a ping to
 *       {@code /app/rescue/{requestId}/location}.</li>
 *   <li>The ping is written to an in-memory map and immediately broadcast on
 *       {@code /topic/rescue/{requestId}} — no database round trip on the hot
 *       path, so the rider sees the marker move with zero latency.</li>
 *   <li>A scheduled flush persists {@code rescuers.base_latitude/longitude}
 *       (and the SQL Server {@code GEOGRAPHY} column) at most every 10 seconds
 *       per rescuer, which keeps SQL Server from thrashing on every GPS tick.</li>
 * </ol>
 *
 * <p>An HTTP fallback ({@code POST /tracking/{requestId}/location}) is exposed
 * for devices where a WebSocket cannot be established (captive portals, some
 * carrier NATs).</p>
 */
@RestController
public class LiveTrackingController {

    private static final Logger log = LoggerFactory.getLogger(LiveTrackingController.class);

    private final SimpMessagingTemplate messaging;
    private final JdbcTemplate jdbc;
    private final RescuerGeoService geo;

    /** Latest known ping per rescuer (used for late joiners + DB flush). */
    private final Map<String, TrackedLocation> latestByRescuer = new ConcurrentHashMap<>();

    /** Rescuers whose in-memory position is newer than what SQL Server holds. */
    private final Map<String, Boolean> pendingFlush = new ConcurrentHashMap<>();

    public LiveTrackingController(SimpMessagingTemplate messaging, JdbcTemplate jdbc, RescuerGeoService geo) {
        this.messaging = messaging;
        this.jdbc = jdbc;
        this.geo = geo;
    }

    private static String authUser(jakarta.servlet.http.HttpServletRequest http) {
        Object v = http == null ? null : http.getAttribute("authUserId");
        return v == null ? "" : String.valueOf(v);
    }

    private boolean isAssignedRescuer(String requestId, String userId) {
        if (requestId == null || requestId.isBlank() || userId == null || userId.isBlank()) return false;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT rescuer_id FROM rescue_requests WHERE request_id = ?", requestId);
        return !rows.isEmpty() && userId.equals(String.valueOf(rows.get(0).get("rescuer_id")));
    }

    private boolean isRequestRider(String requestId, String userId) {
        if (requestId == null || requestId.isBlank() || userId == null || userId.isBlank()) return false;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT rider_id FROM rescue_requests WHERE request_id = ?", requestId);
        return !rows.isEmpty() && userId.equals(String.valueOf(rows.get(0).get("rider_id")));
    }

    // ------------------------------------------------------------ ingestion

    /**
     * Canonical App-to-backend destination. The rescuer app publishes the whole
     * {@link TrackedLocation} (requestId included) to {@code /app/rescuer.location}.
     */
    @MessageMapping("/rescuer.location")
    public void onRescuerLocation(@Payload TrackedLocation ping) {
        if (ping == null) {
            return;
        }
        String requestId = ping.getRequestId() == null ? "" : ping.getRequestId();
        accept(requestId, ping);
    }

    /**
     * Backward-compatible alias used by older app builds. Kept so an in-flight
     * rescue is not broken by an app update.
     */
    @MessageMapping("/rescue/{requestId}/location")
    public void onSocketPing(@DestinationVariable String requestId, @Payload TrackedLocation ping) {
        accept(requestId, ping);
    }

    @PostMapping("/tracking/{requestId}/location")
    public ResponseEntity<TrackedLocation> onHttpPing(
            @PathVariable("requestId") String requestId,
            @RequestBody TrackedLocation ping,
            jakarta.servlet.http.HttpServletRequest http
    ) {
        if (!isAssignedRescuer(requestId, authUser(http))) {
            return ResponseEntity.status(403).build();
        }
        return ResponseEntity.ok(accept(requestId, ping));
    }

    /**
     * REST fallback for devices where a WebSocket cannot be established. The
     * rescuer id comes from the path, the request id from the ping body, so this
     * endpoint drives the exact same broadcast as the STOMP path.
     */
    @PostMapping("/rescuers/{id}/location")
    public ResponseEntity<TrackedLocation> onHttpRescuerLocation(
            @PathVariable("id") String id,
            @RequestBody TrackedLocation ping,
            jakarta.servlet.http.HttpServletRequest http
    ) {
        if (ping == null) {
            return ResponseEntity.badRequest().build();
        }
        if (!authUser(http).equals(id)) {
            return ResponseEntity.status(403).build();
        }
        ping.setRescuerId(id);
        String requestId = ping.getRequestId() == null ? "" : ping.getRequestId();
        if (!isAssignedRescuer(requestId, id)) {
            return ResponseEntity.status(403).build();
        }
        return ResponseEntity.ok(accept(requestId, ping));
    }

    // -------------------------------------------------------- rider live GPS

    /**
     * A rider waiting at the breakdown spot streams their phone GPS here so the
     * rescuer sees the live (blue) dot in addition to the pinned breakdown spot.
     * Broadcast only - never written to SQL on the hot path.
     */
    @MessageMapping("/rider.location")
    public void onRiderLocation(@Payload RiderLocation ping) {
        if (ping == null) {
            return;
        }
        String requestId = ping.getRequestId() == null ? "" : ping.getRequestId();
        if (requestId.isBlank()) {
            return;
        }
        ping.setTimestamp(ping.getTimestamp() <= 0 ? System.currentTimeMillis() : ping.getTimestamp());
        messaging.convertAndSend("/topic/rescue." + requestId + ".rider", ping);
    }

    /** REST fallback for rider GPS when the WebSocket cannot be established. */
    @PostMapping("/tracking/{requestId}/rider")
    public ResponseEntity<RiderLocation> onHttpRiderLocation(
            @PathVariable("requestId") String requestId,
            @RequestBody RiderLocation ping,
            jakarta.servlet.http.HttpServletRequest http
    ) {
        if (ping == null) {
            return ResponseEntity.badRequest().build();
        }
        if (!isRequestRider(requestId, authUser(http))) {
            return ResponseEntity.status(403).build();
        }
        ping.setRequestId(requestId);
        ping.setTimestamp(ping.getTimestamp() <= 0 ? System.currentTimeMillis() : ping.getTimestamp());
        messaging.convertAndSend("/topic/rescue." + requestId + ".rider", ping);
        return ResponseEntity.ok(ping);
    }

    // ------------------------------------------------------------- snapshot

    /**
     * Late-joiner snapshot: a rider that opens the tracking screen after the
     * rescuer already started moving gets the last known position immediately
     * instead of waiting for the next GPS tick.
     */
    @GetMapping("/tracking/{requestId}")
    public ResponseEntity<List<TrackedLocation>> snapshot(@PathVariable("requestId") String requestId) {
        List<TrackedLocation> out = new ArrayList<>();
        for (TrackedLocation ping : latestByRescuer.values()) {
            if (requestId.equals(ping.getRequestId())) {
                out.add(ping);
            }
        }
        return ResponseEntity.ok(out);
    }

    @GetMapping("/tracking/rescuer/{rescuerId}")
    public ResponseEntity<List<TrackedLocation>> snapshotForRescuer(@PathVariable("rescuerId") String rescuerId) {
        TrackedLocation ping = latestByRescuer.get(rescuerId);
        if (ping == null) {
            return ResponseEntity.ok(new ArrayList<>());
        }
        return ResponseEntity.ok(List.of(ping));
    }

    // ---------------------------------------------------------- persistence

    /**
     * Flushes dirty positions to SQL Server every 10 seconds. Failures are
     * logged and retried on the next tick; the live stream is never blocked by
     * a slow or unavailable database.
     */
    @Scheduled(fixedDelayString = "${mcrescue.tracking.flush-ms:10000}")
    public void flushToDatabase() {
        for (String rescuerId : new ArrayList<>(pendingFlush.keySet())) {
            TrackedLocation ping = latestByRescuer.get(rescuerId);
            if (ping == null) {
                pendingFlush.remove(rescuerId);
                continue;
            }
            try {
                jdbc.update(
                        "UPDATE rescuers SET base_latitude = ?, base_longitude = ? WHERE rescuer_id = ?",
                        ping.getLatitude(), ping.getLongitude(), rescuerId);
                geo.syncGeo(rescuerId, ping.getLatitude(), ping.getLongitude());
                pendingFlush.remove(rescuerId);
            } catch (Exception e) {
                log.warn("Could not persist live location for rescuer {} (will retry): {}",
                        rescuerId, e.getMessage());
            }
        }
    }

    // -------------------------------------------------------------- helpers

    private TrackedLocation accept(String requestId, TrackedLocation ping) {
        Objects.requireNonNull(ping, "ping");
        ping.setRequestId(requestId);
        ping.setRescuerId(ping.getRescuerId() == null ? "" : ping.getRescuerId());
        ping.setTimestamp(ping.getTimestamp() <= 0 ? System.currentTimeMillis() : ping.getTimestamp());

        if (!ping.getRescuerId().isBlank()) {
            latestByRescuer.put(ping.getRescuerId(), ping);
            pendingFlush.put(ping.getRescuerId(), Boolean.TRUE);
        }

        // Zero-latency fan-out: the rider's map receives this before any JDBC write.
        // Both destinations are published so old and new app builds see the ping.
        messaging.convertAndSend("/topic/rescue/" + requestId, ping);
        messaging.convertAndSend("/topic/rescue." + requestId, ping);
        return ping;
    }

    /**
     * Idle-browsing feed: riders already requesting help render every online
     * rescuer on the map. Broadcasting the list (throttled to the flush interval)
     * keeps that layer fresh without a poll storm from every rider device.
     */
    @Scheduled(fixedDelayString = "${mcrescue.tracking.available-flush-ms:10000}")
    public void broadcastAvailableRescuers() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT rescuer_id, name, type, contact_number, base_latitude, base_longitude "
                            + "FROM rescuers WHERE available = 1");
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                Map<String, Object> m = new HashMap<>();
                m.put("rescuerId", r.get("rescuer_id"));
                m.put("name", r.get("name"));
                m.put("type", r.get("type"));
                m.put("contactNumber", r.get("contact_number"));
                m.put("servicesOffered", new ArrayList<>());
                m.put("available", true);
                m.put("baseLatitude", r.get("base_latitude"));
                m.put("baseLongitude", r.get("base_longitude"));
                m.put("role", "RESCUER");
                m.put("deviceToken", "");
                m.put("createdAt", 0);
                out.add(m);
            }
            messaging.convertAndSend("/topic/rescuers.available", out);
        } catch (Exception e) {
            log.debug("Could not broadcast available rescuers: {}", e.getMessage());
        }
    }

}
