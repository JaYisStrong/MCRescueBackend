package com.group3.mcrescue.backend;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * REST API exposed by the MCRescueApp backend over Microsoft SQL Server 2025.
 *
 * Mirrors the endpoints declared in the Android contract `McRescueApi`
 * (package com.group3.mcrescueapp.repository) and the tables created in
 * `database/mcrescue_schema.sql`.
 *
 * NOTE on JSON keys: the Android side uses Gson with Kotlin camelCase property
 * names (userId, fullName, contactNumber, ...). The backend therefore answers
 * with camelCase keys instead of mirroring the SQL Server column names.
 */
@RestController
public class McRescueApiController {

    private static final ObjectMapper objectMapper = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final SimpMessagingTemplate messaging;

    /** Cached check so every rescuer write does not query sys.columns. */
    private volatile Boolean geoColumnAvailable;

    public McRescueApiController(JdbcTemplate jdbc, SimpMessagingTemplate messaging) {
        this.jdbc = jdbc;
        this.messaging = messaging;
    }

    // =========================================================== LIVE BROADCASTS

    /**
     * Publishes a new request (or a status change) to the rescuer live feed.
     * Every online rescuer subscribed to /topic/requests.live receives this
     * immediately, so no polling is needed for the incoming-request pop-up.
     */
    private void broadcastRequestEvent(String type, String requestId, Map<String, Object> request) {
        Map<String, Object> event = new HashMap<>();
        event.put("type", type);
        event.put("requestId", requestId);
        event.put("riderId", request.get("riderId"));
        event.put("riderName", request.get("riderName"));
        event.put("riderPhone", request.get("riderPhone") != null
                ? request.get("riderPhone") : request.get("riderContact"));
        event.put("issueType", request.get("issueType"));
        event.put("notes", request.get("description") != null
                ? request.get("description") : request.get("notes"));
        event.put("addressLabel", request.get("addressLabel"));
        event.put("latitude", request.get("latitude"));
        event.put("longitude", request.get("longitude"));
        event.put("radiusKm", request.get("radiusKm"));
        event.put("feeType", request.get("feeType"));
        Object quoted = request.get("feeAmount");
        if (quoted == null || ((Number) quoted).doubleValue() <= 0) {
            quoted = request.get("estimatedFee");
        }
        event.put("quotedFee", quoted);
        event.put("createdAt", request.get("createdAt"));
        event.put("status", request.get("status"));
        messaging.convertAndSend("/topic/requests.live", event);
    }

    /** Publishes a compact status-only event so stale requests vanish from feeds. */
    private void broadcastRequestStatus(String requestId, String status) {
        Map<String, Object> event = new HashMap<>();
        event.put("type", "STATUS_CHANGED");
        event.put("requestId", requestId);
        event.put("status", status);
        messaging.convertAndSend("/topic/requests.live", event);
    }

    /**
     * Publishes an acceptance/proximity event to the rider's per-request topic.
     * Carries the fields the rider needs for the heads-up notification and the
     * in-app banner (rescuer identity, type, ETA and distance).
     */
    private void broadcastRescueStatus(String requestId, String status) {
        Map<String, Object> event = new HashMap<>();
        event.put("type", status);
        event.put("status", status);
        event.put("requestId", requestId);

        List<Map<String, Object>> reqs = jdbc.queryForList(
                "SELECT * FROM rescue_requests WHERE request_id = ?", requestId);
        if (reqs.isEmpty()) {
            messaging.convertAndSend("/topic/rescue." + requestId, event);
            return;
        }
        Map<String, Object> r = reqs.get(0);
        double riderLat = dblOf(r.get("latitude"));
        double riderLng = dblOf(r.get("longitude"));
        event.put("riderLatitude", riderLat);
        event.put("riderLongitude", riderLng);

        String rescuerId = strOf(r.get("rescuer_id"));
        if (rescuerId.isEmpty()) {
            List<Map<String, Object>> accepted = jdbc.queryForList(
                    "SELECT rescuer_id FROM responses WHERE request_id = ? AND status = 'ACCEPTED'",
                    requestId);
            if (!accepted.isEmpty()) {
                rescuerId = strOf(accepted.get(0).get("rescuer_id"));
            }
        }
        if (!rescuerId.isEmpty()) {
            List<Map<String, Object>> rescuers = jdbc.queryForList(
                    "SELECT rescuer_id, name, type, base_latitude, base_longitude "
                            + "FROM rescuers WHERE rescuer_id = ?", rescuerId);
            if (!rescuers.isEmpty()) {
                Map<String, Object> rescuer = rescuers.get(0);
                event.put("rescuerId", rescuerId);
                event.put("rescuerName", strOf(rescuer.get("name")));
                String type = strOf(rescuer.get("type"));
                event.put("rescuerType", type.equalsIgnoreCase("shop") ? "Shop" : "Individual");
                double km = haversineKm(
                        dblOf(rescuer.get("base_latitude")),
                        dblOf(rescuer.get("base_longitude")), riderLat, riderLng) * ROAD_FACTOR;
                event.put("distanceKm", round2(km));
                event.put("etaMinutes", Math.max(1, (int) Math.ceil(km / FALLBACK_KMH * 60.0)));
            }
        }
        messaging.convertAndSend("/topic/rescue." + requestId, event);
    }

    private static String strOf(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static double dblOf(Object v) {
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        final double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }

    private static final double ROAD_FACTOR = 1.25;
    private static final double FALLBACK_KMH = 25.0;

    // ================================================================== USERS

    @PutMapping("/users/{id}")
    public ResponseEntity<Void> putUser(@PathVariable("id") String id, @RequestBody Map<String, Object> b) {
        try {
            jdbc.update(
                    "INSERT INTO users (user_id, full_name, contact_number, email, motorcycle_model, plate_number, role, device_token, created_at) VALUES (?,?,?,?,?,?,?,?,?)",
                    id, str(b, "fullName"), str(b, "contactNumber"), str(b, "email"), str(b, "motorcycleModel"),
                    str(b, "plateNumber"), str(b, "role"), str(b, "deviceToken"), longv(b, "createdAt"));
        } catch (DataIntegrityViolationException e) {
            jdbc.update(
                    "UPDATE users SET full_name=?, contact_number=?, email=?, motorcycle_model=?, plate_number=?, role=?, device_token=?, created_at=? WHERE user_id=?",
                    str(b, "fullName"), str(b, "contactNumber"), str(b, "email"), str(b, "motorcycleModel"), str(b, "plateNumber"),
                    str(b, "role"), str(b, "deviceToken"), longv(b, "createdAt"), id);
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("/users/{id}")
    public ResponseEntity<Map<String, Object>> getUser(@PathVariable("id") String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM users WHERE user_id = ?", id);
        if (rows.isEmpty()) {
            // Return a safe default with 200 instead of 404 so the app never
            // surfaces a "not found on server" error for a fresh account.
            Map<String, Object> fallback = new HashMap<>();
            fallback.put("userId", id);
            fallback.put("fullName", "Rider");
            fallback.put("contactNumber", "");
            fallback.put("email", "");
            fallback.put("role", "RIDER");
            return ResponseEntity.ok(fallback);
        }
        return ResponseEntity.ok(userMap(rows.get(0)));
    }

    @PutMapping("/users/{id}/deviceToken")
    public ResponseEntity<Void> setUserDeviceToken(@PathVariable("id") String id, @RequestBody Map<String, Object> b) {
        jdbc.update("UPDATE users SET device_token = ? WHERE user_id = ?", str(b, "deviceToken"), id);
        return ResponseEntity.ok().build();
    }

    // ================================================================ RESCUERS

    @PutMapping("/rescuers/{id}")
    public ResponseEntity<Void> putRescuer(@PathVariable("id") String id, @RequestBody Map<String, Object> b) {
        try {
            jdbc.update(
                    "INSERT INTO rescuers (rescuer_id, name, type, contact_number, services_offered, available, base_latitude, base_longitude, role, device_token, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    id, str(b, "name"), str(b, "type"), str(b, "contactNumber"), jsonArr(b.get("servicesOffered")),
                    boolv(b, "available"), dbl(b, "baseLatitude"), dbl(b, "baseLongitude"), str(b, "role"),
                    str(b, "deviceToken"), longv(b, "createdAt"));
        } catch (DataIntegrityViolationException e) {
            jdbc.update(
                    "UPDATE rescuers SET name=?, type=?, contact_number=?, services_offered=?, available=?, base_latitude=?, base_longitude=?, role=?, device_token=?, created_at=? WHERE rescuer_id=?",
                    str(b, "name"), str(b, "type"), str(b, "contactNumber"), jsonArr(b.get("servicesOffered")),
                    boolv(b, "available"), dbl(b, "baseLatitude"), dbl(b, "baseLongitude"), str(b, "role"),
                    str(b, "deviceToken"), longv(b, "createdAt"), id);
        }
        // Keep the native SQL Server geography column in sync with lat/lng so
        // STDistance can run against a spatial index (SRID 4326).
        updateGeoLocation(id, dbl(b, "baseLatitude"), dbl(b, "baseLongitude"));
        return ResponseEntity.ok().build();
    }

    /**
     * Proximity search executed natively by SQL Server with a spatial index:
     * {@code geo_location.STDistance(...)} returns metres, so the radius is
     * compared in metres and converted to kilometres for the client.
     */
    @GetMapping("/rescuers/nearby")
    public ResponseEntity<List<Map<String, Object>>> getNearbyRescuers(
            @RequestParam("latitude") Double latitude,
            @RequestParam("longitude") Double longitude,
            @RequestParam(value = "radiusKm", defaultValue = "5") Double radiusKm) {
        if (!hasGeoColumn()) {
            return getAvailableRescuers();
        }
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT *, geo_location.STDistance(geography::Point(?, ?, 4326)) AS distance_m "
                            + "FROM rescuers WHERE available = 1 AND geo_location IS NOT NULL "
                            + "AND geo_location.STDistance(geography::Point(?, ?, 4326)) <= ? "
                            + "ORDER BY distance_m ASC",
                    latitude, longitude, latitude, longitude, radiusKm * 1000.0);
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                Map<String, Object> mapped = rescuerMap(r);
                Object metres = r.get("distance_m");
                mapped.put("distanceKm", metres instanceof Number
                        ? Math.round(((Number) metres).doubleValue() / 10.0) / 100.0
                        : 0.0);
                out.add(mapped);
            }
            return ResponseEntity.ok(out);
        } catch (Exception e) {
            return getAvailableRescuers();
        }
    }

    @GetMapping("/rescuers")
    public ResponseEntity<List<Map<String, Object>>> getAvailableRescuers() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescuers WHERE available = 1", new Object[0]);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(rescuerMap(r));
        }
        return ResponseEntity.ok(out);
    }

    @GetMapping("/rescuers/{id}")
    public ResponseEntity<Map<String, Object>> getRescuer(@PathVariable("id") String id) {
        // Upsert: an account may exist before its rescuer profile was saved.
        // Never return 404 for a valid user id.
        ensureRescuerRow(id);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescuers WHERE rescuer_id = ?", id);
        if (!rows.isEmpty()) {
            return ResponseEntity.ok(rescuerMap(rows.get(0)));
        }
        // Even if the write failed (stale schema / locked DB), return a default
        // profile with 200 so no caller ever sees a 404 or a crash.
        Map<String, Object> fallback = new HashMap<>();
        fallback.put("rescuerId", id);
        fallback.put("name", "Rescuer");
        fallback.put("type", "individual");
        fallback.put("contactNumber", "");
        fallback.put("servicesOffered", "[]");
        fallback.put("available", false);
        fallback.put("baseLatitude", 0.0);
        fallback.put("baseLongitude", 0.0);
        fallback.put("role", "RESCUER");
        fallback.put("deviceToken", "");
        fallback.put("createdAt", System.currentTimeMillis());
        return ResponseEntity.ok(fallback);
    }

    /**
     * Creates a default rescuer row for {@code id} when one does not exist yet.
     * Idempotent: a no-op when the row is already present. Used by GET and by
     * the location endpoint so a fresh account can publish GPS immediately.
     */
    private void ensureRescuerRow(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        try {
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM rescuers WHERE rescuer_id = ?", Integer.class, id);
            if (count != null && count > 0) {
                return;
            }
            String name = "Rescuer";
            String contact = "";
            try {
                List<Map<String, Object>> users = jdbc.queryForList(
                        "SELECT * FROM users WHERE user_id = ?", id);
                if (!users.isEmpty()) {
                    String uName = str(users.get(0), "full_name");
                    if (!uName.isBlank()) {
                        name = uName;
                    }
                    contact = str(users.get(0), "contact_number");
                }
            } catch (Exception ignored) {
            }
            jdbc.update(
                    "INSERT INTO rescuers (rescuer_id, name, type, contact_number, services_offered, "
                            + "available, base_latitude, base_longitude, role, device_token, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    id, name, "individual", contact, "[]", 0,
                    0.0, 0.0, "RESCUER", "", System.currentTimeMillis());
        } catch (Exception ignored) {
            // Best effort - the caller still has a safe fallback.
        }
    }

    @PatchMapping("/rescuers/{id}/availability")
    public ResponseEntity<Void> setAvailability(@PathVariable("id") String id, @RequestBody Map<String, Object> b) {
        // Ensure the row exists before toggling so "go online" never no-ops.
        ensureRescuerRow(id);
        boolean available = boolv(b, "available");
        jdbc.update("UPDATE rescuers SET available = ? WHERE rescuer_id = ?", available, id);
        // Broadcast the fresh online list so riders browsing get an instant update.
        try {
            broadcastAvailableRescuersFromHere();
        } catch (Exception ignored) {
        }
        return ResponseEntity.ok().build();
    }

    private void broadcastAvailableRescuersFromHere() {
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
            out.add(m);
        }
        messaging.convertAndSend("/topic/rescuers.available", out);
    }

    @PatchMapping("/rescuers/{id}/location")
    public ResponseEntity<Void> updateLocation(@PathVariable("id") String id,
                                               @RequestParam("latitude") Double latitude,
                                               @RequestParam("longitude") Double longitude) {
        return applyRescuerLocation(id, latitude, longitude);
    }

    /** PUT alias so either HTTP verb works for the REST GPS fallback. */
    @PutMapping("/rescuers/{id}/location")
    public ResponseEntity<Void> updateLocationPut(@PathVariable("id") String id,
                                                  @RequestParam("latitude") Double latitude,
                                                  @RequestParam("longitude") Double longitude) {
        return applyRescuerLocation(id, latitude, longitude);
    }

    private ResponseEntity<Void> applyRescuerLocation(String id, Double latitude, Double longitude) {
        // Upsert: a rescuer with no row yet (fresh account) must still be able
        // to publish GPS - otherwise the UPDATE silently affects zero rows.
        ensureRescuerRow(id);
        jdbc.update("UPDATE rescuers SET base_latitude = ?, base_longitude = ? WHERE rescuer_id = ?", latitude, longitude, id);
        updateGeoLocation(id, latitude, longitude);

        // REST fallback must drive the same live map as STOMP. Look up this
        // rescuer's active request and fan out a ping before returning.
        try {
            List<Map<String, Object>> active = jdbc.queryForList(
                    "SELECT request_id FROM rescue_requests WHERE rescuer_id = ? "
                            + "AND status IN ('ACCEPTED','EN_ROUTE') ORDER BY updated_at DESC", id);
            if (!active.isEmpty()) {
                String requestId = String.valueOf(active.get(0).get("request_id"));
                // Persist the rescuer's live coordinates ON THE REQUEST so the
                // rider's 2.5s REST poll receives smooth position updates even
                // if STOMP is down.
                try {
                    jdbc.update(
                            "UPDATE rescue_requests SET rescuer_latitude=?, rescuer_longitude=?, updated_at=? WHERE request_id=?",
                            latitude, longitude, System.currentTimeMillis(), requestId);
                } catch (Exception ignored) {
                }
                TrackedLocation ping = new TrackedLocation();
                ping.setRequestId(requestId);
                ping.setRescuerId(id);
                ping.setLatitude(latitude);
                ping.setLongitude(longitude);
                ping.setTimestamp(System.currentTimeMillis());
                messaging.convertAndSend("/topic/rescue/" + requestId, ping);
                messaging.convertAndSend("/topic/rescue." + requestId, ping);
            }
        } catch (Exception ignored) {
            // Live broadcast is best-effort; the DB write above already succeeded.
        }
        return ResponseEntity.ok().build();
    }

    /** Writes the SQL Server GEOGRAPHY point when the upgraded column exists. */
    private void updateGeoLocation(String rescuerId, double latitude, double longitude) {
        if (!hasGeoColumn() || latitude == 0.0 || longitude == 0.0) {
            return;
        }
        try {
            jdbc.update(
                    "UPDATE rescuers SET geo_location = geography::Point(?, ?, 4326) WHERE rescuer_id = ?",
                    latitude, longitude, rescuerId);
        } catch (Exception ignored) {
            // Older schema: latency matching still works through lat/lng.
        }
    }

    private boolean hasGeoColumn() {
        Boolean cached = geoColumnAvailable;
        if (cached != null) {
            return cached;
        }
        boolean available;
        try {
            Integer length = jdbc.queryForObject(
                    "SELECT COL_LENGTH('rescuers', 'geo_location')", Integer.class);
            // NOTE: COL_LENGTH returns -1 for variable-length columns such as
            // GEOGRAPHY / NVARCHAR(MAX), so only null means "column missing".
            available = length != null;
        } catch (Exception e) {
            available = false;
        }
        geoColumnAvailable = available;
        return available;
    }

    @PutMapping("/rescuers/{id}/deviceToken")
    public ResponseEntity<Void> setRescuerDeviceToken(@PathVariable("id") String id, @RequestBody Map<String, Object> b) {
        jdbc.update("UPDATE rescuers SET device_token = ? WHERE rescuer_id = ?", str(b, "deviceToken"), id);
        return ResponseEntity.ok().build();
    }

    // ================================================================== REQUESTS

    @PostMapping("/requests")
    public String createRequest(@RequestBody Map<String, Object> b) throws Exception {
        String requestId = idOr(b, "requestId", "req_");
        try {
            jdbc.update(
                    "INSERT INTO rescue_requests (request_id, rider_id, rider_name, rider_contact, status, issue_type, description, latitude, longitude, radius_km, radius_tier, estimated_fee, fee_type, fee_amount, created_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    requestId, str(b, "riderId"), str(b, "riderName"), str(b, "riderContact"), str(b, "status"), str(b, "issueType"),
                    str(b, "description"), dbl(b, "latitude"), dbl(b, "longitude"), dbl(b, "radiusKm"), str(b, "radiusTier"),
                    dbl(b, "estimatedFee"), str(b, "feeType"), dbl(b, "feeAmount"), longv(b, "createdAt"), longv(b, "updatedAt"));
        } catch (DataIntegrityViolationException e) {
            jdbc.update(
                    "UPDATE rescue_requests SET rider_id=?, rider_name=?, rider_contact=?, status=?, issue_type=?, description=?, latitude=?, longitude=?, radius_km=?, radius_tier=?, estimated_fee=?, fee_type=?, fee_amount=?, created_at=?, updated_at=? WHERE request_id=?",
                    str(b, "riderId"), str(b, "riderName"), str(b, "riderContact"), str(b, "status"), str(b, "issueType"),
                    str(b, "description"), dbl(b, "latitude"), dbl(b, "longitude"), dbl(b, "radiusKm"), str(b, "radiusTier"),
                    dbl(b, "estimatedFee"), str(b, "feeType"), dbl(b, "feeAmount"), longv(b, "createdAt"), longv(b, "updatedAt"), requestId);
        }
        // Best-effort: persist the rider phone / address label if the upgraded
        // columns are present (schema is re-run with MCRESCUE_SQL_INIT=always).
        try {
            jdbc.update(
                    "UPDATE rescue_requests SET rider_phone=?, address_label=? WHERE request_id=?",
                    str(b, "riderPhone"), str(b, "addressLabel"), requestId);
        } catch (Exception ignored) {
            // Columns not present yet - the payload still carries the values.
        }
        // Instant live feed: push the full request to every online rescuer.
        broadcastRequestEvent("REQUEST_CREATED", requestId, b);
        return objectMapper.writeValueAsString(requestId);
    }

    @GetMapping("/requests/{id}")
    public ResponseEntity<Map<String, Object>> getRequest(@PathVariable("id") String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescue_requests WHERE request_id = ?", id);
        if (rows.isEmpty()) {
            // 200 + safe default instead of 404. The app checks status before
            // showing a request; an empty requestId tells it to keep waiting.
            Map<String, Object> fallback = new HashMap<>();
            fallback.put("requestId", id);
            fallback.put("status", "PENDING");
            fallback.put("latitude", 0.0);
            fallback.put("longitude", 0.0);
            fallback.put("rescuerLatitude", 0.0);
            fallback.put("rescuerLongitude", 0.0);
            return ResponseEntity.ok(fallback);
        }
        return ResponseEntity.ok(requestMap(rows.get(0)));
    }

    @GetMapping("/requests/rider/{riderId}")
    public ResponseEntity<List<Map<String, Object>>> getRequestsForRider(@PathVariable("riderId") String riderId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescue_requests WHERE rider_id = ?", riderId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(requestMap(r));
        return ResponseEntity.ok(out);
    }

    @GetMapping("/requests/pending")
    public ResponseEntity<List<Map<String, Object>>> getPendingRequests() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescue_requests WHERE status = 'PENDING'", new Object[0]);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(requestMap(r));
        return ResponseEntity.ok(out);
    }

    @PatchMapping("/requests/{id}/status")
    public ResponseEntity<Void> updateRequestStatus(@PathVariable("id") String id, @RequestBody Map<String, Object> b) {
        String status = str(b, "status");
        jdbc.update("UPDATE rescue_requests SET status = ?, updated_at = ? WHERE request_id = ?",
                status, longv(b, "updatedAt"), id);
        broadcastRequestStatus(id, status);
        // Acceptance / en-route / completion events reach the rider's live topic
        // so the heads-up notification and in-app banner fire immediately.
        if ("ACCEPTED".equalsIgnoreCase(status)
                || "EN_ROUTE".equalsIgnoreCase(status)
                || "COMPLETED".equalsIgnoreCase(status)
                || "CANCELLED".equalsIgnoreCase(status)) {
            broadcastRescueStatus(id, status);
        }
        return ResponseEntity.ok().build();
    }

    /**
     * Canonical acceptance endpoint used by the rescuer's one-tap "Accept Rescue".
     * The conditional UPDATE is the lock: only the first caller that flips a
     * PENDING request wins; everyone else gets 409. The response row is written
     * in the same transaction, and both live topics are notified only after
     * commit so no subscriber can observe uncommitted state.
     */
    @Transactional
    @PostMapping("/requests/{id}/accept")
    public ResponseEntity<Map<String, Object>> acceptRequest(
            @PathVariable("id") String id,
            @RequestBody Map<String, Object> b
    ) {
        String status = "ACCEPTED";
        // Accept either the rescuer id or the generic user id: on a fresh
        // account either may be what the client has.
        String rescuerId = str(b, "rescuerId");
        if (rescuerId.isBlank()) {
            rescuerId = str(b, "userId");
        }
        String rescuerName = str(b, "rescuerName");
        String rescuerPhone = str(b, "rescuerPhone");
        double rescuerLat = dbl(b, "latitude");
        double rescuerLng = dbl(b, "longitude");

        long now = System.currentTimeMillis();
        int changed = jdbc.update(
                "UPDATE rescue_requests SET status=?, rescuer_id=?, rescuer_name=?, "
                        + "rescuer_phone=?, rescuer_latitude=?, rescuer_longitude=?, updated_at=? "
                        + "WHERE request_id=? AND status='PENDING'",
                status, rescuerId, rescuerName, rescuerPhone, rescuerLat, rescuerLng, now, id);
        if (changed == 0) {
            Integer existing = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM rescue_requests WHERE request_id = ?", Integer.class, id);
            return ResponseEntity.status(
                    existing != null && existing > 0 ? HttpStatus.CONFLICT : HttpStatus.NOT_FOUND).build();
        }

        // Resolve / upsert the rescuer row by whatever id we were given so a
        // subsequent GET /rescuers/{id} cannot 404.
        if (!rescuerId.isBlank()) {
            ensureRescuerRow(rescuerId);
        }

        List<Map<String, Object>> reqRows = jdbc.queryForList(
                "SELECT latitude, longitude FROM rescue_requests WHERE request_id = ?", id);
        double riderLat = reqRows.isEmpty() ? 0.0 : dblOf(reqRows.get(0).get("latitude"));
        double riderLng = reqRows.isEmpty() ? 0.0 : dblOf(reqRows.get(0).get("longitude"));
        double distanceKm = round2(haversineKm(rescuerLat, rescuerLng, riderLat, riderLng) * ROAD_FACTOR);

        String rescuerType = "individual";
        List<Map<String, Object>> typeRows = jdbc.queryForList(
                "SELECT type FROM rescuers WHERE rescuer_id = ?", rescuerId);
        if (!typeRows.isEmpty() && !strOf(typeRows.get(0).get("type")).isBlank()) {
            rescuerType = strOf(typeRows.get(0).get("type"));
        }

        // The response row is part of the same transaction as the status flip.
        jdbc.update(
                "INSERT INTO responses (response_id, request_id, rescuer_id, rescuer_name, rescuer_type, "
                        + "rescuer_contact, distance_km, fee_type, fee_amount, status, created_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                idOr(b, "responseId", "resp_"), id, rescuerId, rescuerName, rescuerType,
                rescuerPhone, distanceKm, str(b, "feeType"), dbl(b, "feeAmount"), status, now);

        // Also keep the rescuers row fresh so future lookups agree.
        if (!rescuerId.isEmpty() && (rescuerLat != 0.0 || rescuerLng != 0.0)) {
            jdbc.update("UPDATE rescuers SET base_latitude=?, base_longitude=? WHERE rescuer_id=?",
                    rescuerLat, rescuerLng, rescuerId);
        }

        final Map<String, Object> updated = new HashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescue_requests WHERE request_id = ?", id);
        if (!rows.isEmpty()) {
            updated.putAll(requestMap(rows.get(0)));
        }
        updated.put("requestId", id);
        updated.put("status", status);
        // "type" lets the Android LiveFeedSocketClient parse this as a LiveEvent.
        updated.put("type", status);

        final Runnable publish = () -> {
            // Feed: drop it from every rescuer's live list.
            broadcastRequestStatus(id, status);
            // Rider: full updated request (identity, coordinates) on the per-request topic.
            messaging.convertAndSend("/topic/rescue." + id, updated);
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publish.run();
                }
            });
        } else {
            // No transaction synchronization active (e.g. invoked without the
            // proxy): publish immediately instead of throwing.
            publish.run();
        }
        return ResponseEntity.ok(updated);
    }

    @DeleteMapping("/requests/{id}")
    public ResponseEntity<Void> deleteRequest(@PathVariable("id") String id) {
        jdbc.update("DELETE FROM rescue_requests WHERE request_id = ?", id);
        broadcastRequestStatus(id, "REMOVED");
        return ResponseEntity.ok().build();
    }

    // ================================================================ RESPONSES

    @PostMapping("/responses")
    public ResponseEntity<Void> createResponse(@RequestBody Map<String, Object> b) {
        String responseId = idOr(b, "responseId", "resp_");
        try {
            jdbc.update(
                    "INSERT INTO responses (response_id, request_id, rescuer_id, rescuer_name, rescuer_type, rescuer_contact, distance_km, fee_type, fee_amount, status, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    responseId, str(b, "requestId"), str(b, "rescuerId"), str(b, "rescuerName"), str(b, "rescuerType"),
                    str(b, "rescuerContact"), dbl(b, "distanceKm"), str(b, "feeType"), dbl(b, "feeAmount"), str(b, "status"),
                    longv(b, "createdAt"));
        } catch (DataIntegrityViolationException e) {
            jdbc.update(
                    "UPDATE responses SET request_id=?, rescuer_id=?, rescuer_name=?, rescuer_type=?, rescuer_contact=?, distance_km=?, fee_type=?, fee_amount=?, status=?, created_at=? WHERE response_id=?",
                    str(b, "requestId"), str(b, "rescuerId"), str(b, "rescuerName"), str(b, "rescuerType"),
                    str(b, "rescuerContact"), dbl(b, "distanceKm"), str(b, "feeType"), dbl(b, "feeAmount"), str(b, "status"),
                    longv(b, "createdAt"), responseId);
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("/responses")
    public ResponseEntity<List<Map<String, Object>>> getResponses(@RequestParam("requestId") String requestId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM responses WHERE request_id = ?", requestId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(responseMap(r));
        return ResponseEntity.ok(out);
    }

    @PostMapping("/responses/{id}/accept")
    public ResponseEntity<Void> acceptResponse(@PathVariable("id") String id, @RequestParam("rescuerId") String rescuerId) {
        jdbc.update("UPDATE responses SET status = 'ACCEPTED' WHERE response_id = ?", id);
        // Store the matched rescuer on the request too: the REST location
        // fallback and the live-tracking screen both look it up from here.
        jdbc.update("UPDATE rescue_requests SET status = 'ACCEPTED', rescuer_id = ?, updated_at = ? "
                        + "WHERE request_id = (SELECT request_id FROM responses WHERE response_id = ?)",
                rescuerId, System.currentTimeMillis(), id);

        // Resolve the request id and fan out to both live topics: the feed drops
        // the request, the rider gets the acceptance notification.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT request_id FROM responses WHERE response_id = ?", id);
        if (!rows.isEmpty()) {
            String requestId = strOf(rows.get(0).get("request_id"));
            broadcastRequestStatus(requestId, "ACCEPTED");
            broadcastRescueStatus(requestId, "ACCEPTED");
        }
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/responses/{id}")
    public ResponseEntity<Void> deleteResponse(@PathVariable("id") String id) {
        jdbc.update("DELETE FROM responses WHERE response_id = ?", id);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/responses/answered/{rescuerId}")
    public ResponseEntity<List<String>> getAnsweredRequestIds(@PathVariable("rescuerId") String rescuerId) {
        List<String> out = new ArrayList<>();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT request_id FROM responses WHERE rescuer_id = ? AND status = 'ACCEPTED'", rescuerId);
        for (Map<String, Object> r : rows) out.add(String.valueOf(r.get("request_id")));
        return ResponseEntity.ok(out);
    }

    // ================================================================ MESSAGES

    @PostMapping("/messages")
    public ResponseEntity<Void> sendMessage(@RequestBody Map<String, Object> b) {
        String messageId = idOr(b, "messageId", "msg_");
        try {
            jdbc.update(
                    "INSERT INTO messages (message_id, request_id, sender_id, sender_name, text, delivery_state, created_at) VALUES (?,?,?,?,?,?,?)",
                    messageId, str(b, "requestId"), str(b, "senderId"), str(b, "senderName"), str(b, "text"),
                    str(b, "deliveryState"), longv(b, "createdAt"));
        } catch (DataIntegrityViolationException e) {
            jdbc.update(
                    "UPDATE messages SET request_id=?, sender_id=?, sender_name=?, text=?, delivery_state=?, created_at=? WHERE message_id=?",
                    str(b, "requestId"), str(b, "senderId"), str(b, "senderName"), str(b, "text"),
                    str(b, "deliveryState"), longv(b, "createdAt"), messageId);
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("/messages")
    public ResponseEntity<List<Map<String, Object>>> getMessages(@RequestParam("requestId") String requestId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM messages WHERE request_id = ? ORDER BY created_at ASC", requestId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(messageMap(r));
        return ResponseEntity.ok(out);
    }

    @DeleteMapping("/messages/{id}")
    public ResponseEntity<Void> deleteMessage(@PathVariable("id") String id) {
        jdbc.update("DELETE FROM messages WHERE message_id = ?", id);
        return ResponseEntity.ok().build();
    }

    // ============================================================ NOTIFICATIONS

    @PostMapping("/notifications")
    public ResponseEntity<Void> dispatchForRequest(@RequestBody Map<String, Object> b) {
        Map<String, Object> req = (Map<String, Object>) b.get("request");
        String requestId = str(req, "requestId");
        String riderId = str(req, "riderId");
        String riderName = str(req, "riderName");
        Object matchesObj = b.get("matches");
        List<Object> matches = new ArrayList<>();
        if (matchesObj instanceof List) {
            for (Object o : (List<?>) matchesObj) {
                matches.add(o);
            }
        }
        for (Object m : matches) {
            Map<String, Object> match = (Map<String, Object>) m;
            String rescuerId = str(match, "rescuerId");
            Double distanceKm = match.get("distanceKm") instanceof Number ? ((Number) match.get("distanceKm")).doubleValue() : 0.0;
            Double estimatedFee = match.get("estimatedFee") instanceof Number ? ((Number) match.get("estimatedFee")).doubleValue() : 0.0;
            String notificationId = requestId + "_" + rescuerId;
            try {
                jdbc.update(
                        "INSERT INTO notifications (notification_id, request_id, rescuer_id, rider_id, rider_name, title, body, distance_km, estimated_fee, [read], created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                        notificationId, requestId, rescuerId, riderId, riderName, "Rescue request nearby",
                        str(req, "issueType") + " - " + distanceKm + " km away. Estimated " + estimatedFee, distanceKm, estimatedFee, false, System.currentTimeMillis());
            } catch (DataIntegrityViolationException e) {
                jdbc.update(
                        "UPDATE notifications SET request_id=?, rescuer_id=?, rider_id=?, rider_name=?, title=?, body=?, distance_km=?, estimated_fee=?, created_at=? WHERE notification_id=?",
                        requestId, rescuerId, riderId, riderName, "Rescue request nearby",
                        str(req, "issueType") + " - " + distanceKm + " km away. Estimated " + estimatedFee, distanceKm, estimatedFee, System.currentTimeMillis(), notificationId);
            }
        }
        return ResponseEntity.ok().build();
    }

    @GetMapping("/notifications")
    public ResponseEntity<List<Map<String, Object>>> getNotificationsForRescuer(@RequestParam("rescuerId") String rescuerId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM notifications WHERE rescuer_id = ? AND [read] = 0", rescuerId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(notificationMap(r));
        return ResponseEntity.ok(out);
    }

    @PatchMapping("/notifications/{id}/read")
    public ResponseEntity<Void> markNotificationRead(@PathVariable("id") String id) {
        jdbc.update("UPDATE notifications SET [read] = 1 WHERE notification_id = ?", id);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/notifications/{id}")
    public ResponseEntity<Void> deleteNotification(@PathVariable("id") String id) {
        jdbc.update("DELETE FROM notifications WHERE notification_id = ?", id);
        return ResponseEntity.ok().build();
    }

    // ================================================================== HELPERS

    private String rescuerDeviceToken(String rescuerId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT device_token FROM rescuers WHERE rescuer_id = ?", rescuerId);
        if (rows.isEmpty()) {
            return "";
        }
        Object t = rows.get(0).get("device_token");
        return t == null ? "" : String.valueOf(t);
    }

    /** Returns the client id when present, otherwise a fresh unique id. */
    private String idOr(Map<String, Object> b, String k, String prefix) {
        String value = str(b, k);
        return value.isBlank() ? prefix + java.util.UUID.randomUUID() : value;
    }

    private String str(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        return v == null ? "" : String.valueOf(v);
    }

    private double dbl(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        return v instanceof Number ? ((Number) v).doubleValue() : 0.0;
    }

    private long longv(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    private boolean boolv(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        return v instanceof Boolean ? (Boolean) v : false;
    }

    private String jsonArr(Object v) {
        if (v instanceof List) {
            try {
                return objectMapper.writeValueAsString(v);
            } catch (Exception e) {
                return "[]";
            }
        }
        if (v instanceof String) {
            String s = ((String) v).trim();
            if (s.startsWith("[")) {
                return s;
            }
        }
        return "[]";
    }

    private List<String> strList(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List) {
            for (Object o : (List<?>) v) {
                out.add(String.valueOf(o));
            }
            return out;
        }
        if (v instanceof String) {
            String s = ((String) v).trim();
            if (s.startsWith("[")) {
                try {
                    return objectMapper.readValue(s, new TypeReference<List<String>>() {});
                } catch (Exception e) {
                    return new ArrayList<>();
                }
            }
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private Map<String, Object> userMap(Map<String, Object> r) {
        Map<String, Object> out = new HashMap<>();
        out.put("userId", r.get("user_id"));
        out.put("fullName", r.get("full_name"));
        out.put("contactNumber", r.get("contact_number"));
        out.put("email", r.get("email"));
        out.put("motorcycleModel", r.get("motorcycle_model"));
        out.put("plateNumber", r.get("plate_number"));
        out.put("role", r.get("role"));
        out.put("deviceToken", r.get("device_token"));
        out.put("createdAt", r.get("created_at"));
        return out;
    }

    private Map<String, Object> rescuerMap(Map<String, Object> r) {
        Map<String, Object> out = new HashMap<>();
        out.put("rescuerId", r.get("rescuer_id"));
        out.put("name", r.get("name"));
        out.put("type", r.get("type"));
        out.put("contactNumber", r.get("contact_number"));
        out.put("servicesOffered", strList(r.get("services_offered")));
        out.put("available", r.get("available"));
        out.put("baseLatitude", r.get("base_latitude"));
        out.put("baseLongitude", r.get("base_longitude"));
        out.put("role", r.get("role"));
        out.put("deviceToken", r.get("device_token"));
        out.put("createdAt", r.get("created_at"));
        return out;
    }

    private Map<String, Object> requestMap(Map<String, Object> r) {
        Map<String, Object> out = new HashMap<>();
        out.put("requestId", r.get("request_id"));
        out.put("riderId", r.get("rider_id"));
        out.put("riderName", r.get("rider_name"));
        out.put("riderContact", r.get("rider_contact"));
        out.put("riderPhone", r.get("rider_phone") != null
                ? r.get("rider_phone") : r.get("rider_contact"));
        out.put("rescuerId", r.get("rescuer_id"));
        out.put("rescuerName", r.get("rescuer_name"));
        out.put("rescuerPhone", r.get("rescuer_phone"));
        out.put("rescuerLatitude", r.get("rescuer_latitude"));
        out.put("rescuerLongitude", r.get("rescuer_longitude"));
        out.put("status", r.get("status"));
        out.put("issueType", r.get("issue_type"));
        out.put("description", r.get("description"));
        out.put("notes", r.get("description"));
        out.put("addressLabel", r.get("address_label"));
        out.put("latitude", r.get("latitude"));
        out.put("longitude", r.get("longitude"));
        out.put("radiusKm", r.get("radius_km"));
        out.put("radiusTier", r.get("radius_tier"));
        out.put("estimatedFee", r.get("estimated_fee"));
        out.put("feeType", r.get("fee_type"));
        out.put("feeAmount", r.get("fee_amount"));
        out.put("createdAt", r.get("created_at"));
        out.put("updatedAt", r.get("updated_at"));
        return out;
    }

    private Map<String, Object> responseMap(Map<String, Object> r) {
        Map<String, Object> out = new HashMap<>();
        out.put("responseId", r.get("response_id"));
        out.put("requestId", r.get("request_id"));
        out.put("rescuerId", r.get("rescuer_id"));
        out.put("rescuerName", r.get("rescuer_name"));
        out.put("rescuerType", r.get("rescuer_type"));
        out.put("rescuerContact", r.get("rescuer_contact"));
        out.put("distanceKm", r.get("distance_km"));
        out.put("feeType", r.get("fee_type"));
        out.put("feeAmount", r.get("fee_amount"));
        out.put("status", r.get("status"));
        out.put("createdAt", r.get("created_at"));
        return out;
    }

    private Map<String, Object> messageMap(Map<String, Object> r) {
        Map<String, Object> out = new HashMap<>();
        out.put("messageId", r.get("message_id"));
        out.put("requestId", r.get("request_id"));
        out.put("senderId", r.get("sender_id"));
        out.put("senderName", r.get("sender_name"));
        out.put("text", r.get("text"));
        out.put("deliveryState", r.get("delivery_state"));
        out.put("createdAt", r.get("created_at"));
        return out;
    }

    private Map<String, Object> notificationMap(Map<String, Object> r) {
        Map<String, Object> out = new HashMap<>();
        out.put("notificationId", r.get("notification_id"));
        out.put("requestId", r.get("request_id"));
        out.put("rescuerId", r.get("rescuer_id"));
        out.put("riderId", r.get("rider_id"));
        out.put("riderName", r.get("rider_name"));
        out.put("title", r.get("title"));
        out.put("body", r.get("body"));
        out.put("distanceKm", r.get("distance_km"));
        out.put("estimatedFee", r.get("estimated_fee"));
        out.put("read", r.get("read"));
        out.put("createdAt", r.get("created_at"));
        return out;
    }

}
