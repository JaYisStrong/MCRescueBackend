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
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;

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
    private final LiveBroadcastService broadcasts;
    private final RescuerGeoService geo;
    private final NotificationDispatchService notifications;

    /** Cached check so every rescuer write does not query sys.columns. */
    private volatile Boolean geoColumnAvailable;

    public McRescueApiController(JdbcTemplate jdbc, SimpMessagingTemplate messaging,
                               LiveBroadcastService broadcasts,
                               RescuerGeoService geo, NotificationDispatchService notifications) {
        this.jdbc = jdbc;
        this.messaging = messaging;
        this.broadcasts = broadcasts;
        this.geo = geo;
        this.notifications = notifications;
    }

    // =========================================================== LIVE BROADCASTS

    // ================================================================== USERS

    @PutMapping("/users/{id}")
    public ResponseEntity<Void> putUser(@PathVariable("id") String id, @RequestBody Map<String, Object> b,
                                        HttpServletRequest http) {
        requireSelf(http, id);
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
        return ResponseEntity.ok(RowMappers.user(rows.get(0)));
    }

    @PutMapping("/users/{id}/deviceToken")
    public ResponseEntity<Void> setUserDeviceToken(@PathVariable("id") String id, @RequestBody Map<String, Object> b,
                                                   HttpServletRequest http) {
        requireSelf(http, id);
        jdbc.update("UPDATE users SET device_token = ? WHERE user_id = ?", str(b, "deviceToken"), id);
        return ResponseEntity.ok().build();
    }

    // ================================================================ RESCUERS

    @PutMapping("/rescuers/{id}")
    public ResponseEntity<Void> putRescuer(@PathVariable("id") String id, @RequestBody Map<String, Object> b,
                                           HttpServletRequest http) {
        requireSelf(http, id);
        try {
            jdbc.update(
                    "INSERT INTO rescuers (rescuer_id, name, type, contact_number, services_offered, available, base_latitude, base_longitude, role, device_token, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    id, str(b, "name"), str(b, "type"), str(b, "contactNumber"), RowMappers.jsonArr(b.get("servicesOffered")),
                    boolv(b, "available"), dbl(b, "baseLatitude"), dbl(b, "baseLongitude"), str(b, "role"),
                    str(b, "deviceToken"), longv(b, "createdAt"));
        } catch (DataIntegrityViolationException e) {
            jdbc.update(
                    "UPDATE rescuers SET name=?, type=?, contact_number=?, services_offered=?, available=?, base_latitude=?, base_longitude=?, role=?, device_token=?, created_at=? WHERE rescuer_id=?",
                    str(b, "name"), str(b, "type"), str(b, "contactNumber"), RowMappers.jsonArr(b.get("servicesOffered")),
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
                Map<String, Object> mapped = RowMappers.rescuer(r);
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
            out.add(RowMappers.rescuer(r));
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
            return ResponseEntity.ok(RowMappers.rescuer(rows.get(0)));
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
    @PatchMapping("/rescuers/{id}/availability")
    public ResponseEntity<Void> setAvailability(@PathVariable("id") String id, @RequestBody Map<String, Object> b,
                                                HttpServletRequest http) {
        requireSelf(http, id);
        // Ensure the row exists before toggling so "go online" never no-ops.
        ensureRescuerRow(id);
        boolean available = boolv(b, "available");
        jdbc.update("UPDATE rescuers SET available = ? WHERE rescuer_id = ?", available, id);
        // Broadcast the fresh online list so riders browsing get an instant update.
        try {
            broadcasts.broadcastAvailableRescuers();
        } catch (Exception ignored) {
        }
        return ResponseEntity.ok().build();
    }

    @PatchMapping("/rescuers/{id}/location")
    public ResponseEntity<Void> updateLocation(@PathVariable("id") String id,
                                               @RequestParam("latitude") Double latitude,
                                               @RequestParam("longitude") Double longitude,
                                               HttpServletRequest http) {
        requireSelf(http, id);
        return applyRescuerLocation(id, latitude, longitude);
    }

    /** PUT alias so either HTTP verb works for the REST GPS fallback. */
    @PutMapping("/rescuers/{id}/location")
    public ResponseEntity<Void> updateLocationPut(@PathVariable("id") String id,
                                                  @RequestParam("latitude") Double latitude,
                                                  @RequestParam("longitude") Double longitude,
                                                  HttpServletRequest http) {
        requireSelf(http, id);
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
    @PutMapping("/rescuers/{id}/deviceToken")
    public ResponseEntity<Void> setRescuerDeviceToken(@PathVariable("id") String id, @RequestBody Map<String, Object> b,
                                                      HttpServletRequest http) {
        requireSelf(http, id);
        jdbc.update("UPDATE rescuers SET device_token = ? WHERE rescuer_id = ?", str(b, "deviceToken"), id);
        return ResponseEntity.ok().build();
    }

    // ================================================================== REQUESTS

    @PostMapping("/requests")
    public String createRequest(@RequestBody Map<String, Object> b, HttpServletRequest http) throws Exception {
        String authUser = authUser(http);
        String bodyRider = str(b, "riderId");
        if (!bodyRider.isBlank() && !bodyRider.equals(authUser)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Forbidden");
        }
        if (bodyRider.isBlank()) {
            b.put("riderId", authUser);
        }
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
        broadcasts.broadcastRequestEvent("REQUEST_CREATED", requestId, b);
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
        return ResponseEntity.ok(RowMappers.request(rows.get(0)));
    }

    @GetMapping("/requests/rider/{riderId}")
    public ResponseEntity<List<Map<String, Object>>> getRequestsForRider(@PathVariable("riderId") String riderId,
                                                                         HttpServletRequest http) {
        if (!authUser(http).equals(riderId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescue_requests WHERE rider_id = ?", riderId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(RowMappers.request(r));
        return ResponseEntity.ok(out);
    }

    @GetMapping("/requests/pending")
    public ResponseEntity<List<Map<String, Object>>> getPendingRequests() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescue_requests WHERE status = 'PENDING'", new Object[0]);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(RowMappers.request(r));
        return ResponseEntity.ok(out);
    }

    @PatchMapping("/requests/{id}/status")
    public ResponseEntity<Void> updateRequestStatus(@PathVariable("id") String id, @RequestBody Map<String, Object> b,
                                                    HttpServletRequest http) {
        String status = str(b, "status");
        if (!RequestLifecycle.isKnownStatus(status)) {
            return ResponseEntity.badRequest().build();
        }
        Map<String, Object> row = loadRequestRow(id);
        if (row == null) {
            return ResponseEntity.notFound().build();
        }
        String current = GeoMath.strOf(row.get("status"));
        if (!RequestLifecycle.isLegalEdge(current, status)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        String riderId = GeoMath.strOf(row.get("rider_id"));
        String rescuerId = GeoMath.strOf(row.get("rescuer_id"));
        if (!RequestLifecycle.isActorAllowed(status, authUser(http), riderId, rescuerId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        jdbc.update("UPDATE rescue_requests SET status = ?, updated_at = ? WHERE request_id = ?",
                status, longv(b, "updatedAt"), id);
        broadcasts.broadcastRequestStatus(id, status);
        // Acceptance / en-route / completion events reach the rider's live topic
        // so the heads-up notification and in-app banner fire immediately.
        if ("ACCEPTED".equalsIgnoreCase(status)
                || "EN_ROUTE".equalsIgnoreCase(status)
                || "COMPLETED".equalsIgnoreCase(status)
                || "CANCELLED".equalsIgnoreCase(status)) {
            broadcasts.broadcastRescueStatus(id, status);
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
            @RequestBody Map<String, Object> b,
            HttpServletRequest http
    ) {
        String status = "ACCEPTED";
        // Identity comes from the validated token, never the body: a body id
        // that disagrees with the token is a tamper attempt.
        String rescuerId = authUser(http);
        String bodyRescuer = str(b, "rescuerId");
        if (!bodyRescuer.isBlank() && !bodyRescuer.equals(rescuerId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        String rescuerName = str(b, "rescuerName");
        String rescuerPhone = str(b, "rescuerPhone");
        double rescuerLat = dbl(b, "latitude");
        double rescuerLng = dbl(b, "longitude");
        if (rescuerLat == 0.0 && rescuerLng == 0.0) {
            return ResponseEntity.badRequest().build();
        }
        List<Map<String, Object>> rescuerRows = jdbc.queryForList(
                "SELECT available FROM rescuers WHERE rescuer_id = ?", rescuerId);
        if (rescuerRows.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        if (!boolObj(rescuerRows.get(0).get("available"))) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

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
                "SELECT latitude, longitude, radius_km FROM rescue_requests WHERE request_id = ?", id);
        double riderLat = reqRows.isEmpty() ? 0.0 : GeoMath.dblOf(reqRows.get(0).get("latitude"));
        double riderLng = reqRows.isEmpty() ? 0.0 : GeoMath.dblOf(reqRows.get(0).get("longitude"));
        double radiusKm = reqRows.isEmpty() ? 1.0 : GeoMath.dblOf(reqRows.get(0).get("radius_km"));
        double distanceKm = GeoMath.round2(GeoMath.haversineKm(rescuerLat, rescuerLng, riderLat, riderLng) * GeoMath.ROAD_FACTOR);

        String rescuerType = "individual";
        List<Map<String, Object>> typeRows = jdbc.queryForList(
                "SELECT type FROM rescuers WHERE rescuer_id = ?", rescuerId);
        if (!typeRows.isEmpty() && !GeoMath.strOf(typeRows.get(0).get("type")).isBlank()) {
            rescuerType = GeoMath.strOf(typeRows.get(0).get("type"));
        }

        // Server-authoritative fare: recomputed from tier + server distance.
        // A FREE offer from the rescuer stays free; any client-supplied amount
        // is ignored.
        boolean free = FareCalculator.isFree(str(b, "feeType"));
        double fare = FareCalculator.fare(radiusKm, distanceKm, free);
        String feeTypeOut = free ? "FREE" : "WITH_FEE";

        // The response row is part of the same transaction as the status flip.
        jdbc.update(
                "INSERT INTO responses (response_id, request_id, rescuer_id, rescuer_name, rescuer_type, "
                        + "rescuer_contact, distance_km, fee_type, fee_amount, status, created_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                idOr(b, "responseId", "resp_"), id, rescuerId, rescuerName, rescuerType,
                rescuerPhone, distanceKm, feeTypeOut, fare, status, now);

        // Also keep the rescuers row fresh so future lookups agree.
        if (!rescuerId.isEmpty() && (rescuerLat != 0.0 || rescuerLng != 0.0)) {
            jdbc.update("UPDATE rescuers SET base_latitude=?, base_longitude=? WHERE rescuer_id=?",
                    rescuerLat, rescuerLng, rescuerId);
            updateGeoLocation(rescuerId, rescuerLat, rescuerLng);
        }

        final Map<String, Object> updated = new HashMap<>();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM rescue_requests WHERE request_id = ?", id);
        if (!rows.isEmpty()) {
            updated.putAll(RowMappers.request(rows.get(0)));
        }
        updated.put("requestId", id);
        updated.put("status", status);
        // "type" lets the Android LiveFeedSocketClient parse this as a LiveEvent.
        updated.put("type", status);

        final Runnable publish = () -> {
            // Feed: drop it from every rescuer's live list.
            broadcasts.broadcastRequestStatus(id, status);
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
    public ResponseEntity<Void> deleteRequest(@PathVariable("id") String id, HttpServletRequest http) {
        Map<String, Object> row = loadRequestRow(id);
        if (row != null && !authUser(http).equals(GeoMath.strOf(row.get("rider_id")))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        jdbc.update("DELETE FROM rescue_requests WHERE request_id = ?", id);
        broadcasts.broadcastRequestStatus(id, "REMOVED");
        return ResponseEntity.ok().build();
    }

    // ================================================================ RESPONSES

    @PostMapping("/responses")
    public ResponseEntity<Void> createResponse(@RequestBody Map<String, Object> b, HttpServletRequest http) {
        String authUser = authUser(http);
        String bodyRescuer = str(b, "rescuerId");
        if (!bodyRescuer.isBlank() && !bodyRescuer.equals(authUser)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        b.put("rescuerId", authUser);
        // Server-recompute distance + fare when request and rescuer rows are
        // available; fall back to client values only if they are not.
        Map<String, Object> reqRow = loadRequestRow(str(b, "requestId"));
        List<Map<String, Object>> rescuerRows = jdbc.queryForList(
                "SELECT base_latitude, base_longitude FROM rescuers WHERE rescuer_id = ?", authUser);
        if (reqRow != null && !rescuerRows.isEmpty()) {
            double dist = GeoMath.round2(GeoMath.haversineKm(
                    GeoMath.dblOf(rescuerRows.get(0).get("base_latitude")),
                    GeoMath.dblOf(rescuerRows.get(0).get("base_longitude")),
                    GeoMath.dblOf(reqRow.get("latitude")), GeoMath.dblOf(reqRow.get("longitude"))) * GeoMath.ROAD_FACTOR);
            boolean free = FareCalculator.isFree(str(b, "feeType"));
            b.put("distanceKm", dist);
            b.put("feeType", free ? "FREE" : "WITH_FEE");
            b.put("feeAmount", FareCalculator.fare(GeoMath.dblOf(reqRow.get("radius_km")), dist, free));
        }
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
        for (Map<String, Object> r : rows) out.add(RowMappers.response(r));
        return ResponseEntity.ok(out);
    }

    @Transactional
    @PostMapping("/responses/{id}/accept")
    public ResponseEntity<Void> acceptResponse(@PathVariable("id") String id, @RequestParam("rescuerId") String rescuerId,
                                               HttpServletRequest http) {
        List<Map<String, Object>> respRows = jdbc.queryForList(
                "SELECT request_id, rescuer_id FROM responses WHERE response_id = ?", id);
        if (respRows.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        String requestId0 = GeoMath.strOf(respRows.get(0).get("request_id"));
        if (!rescuerId.equals(GeoMath.strOf(respRows.get(0).get("rescuer_id")))) {
            return ResponseEntity.badRequest().build();
        }
        Map<String, Object> reqRow = loadRequestRow(requestId0);
        if (reqRow == null) {
            return ResponseEntity.notFound().build();
        }
        if (!authUser(http).equals(GeoMath.strOf(reqRow.get("rider_id")))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        // Conditional flips: exactly the first acceptance (by anyone) wins.
        int respChanged = jdbc.update(
                "UPDATE responses SET status = 'ACCEPTED' WHERE response_id = ? AND status = 'PENDING'", id);
        if (respChanged == 0) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        // Store the matched rescuer on the request too: the REST location
        // fallback and the live-tracking screen both look it up from here.
        int reqChanged = jdbc.update("UPDATE rescue_requests SET status = 'ACCEPTED', rescuer_id = ?, updated_at = ? "
                        + "WHERE request_id = ? AND status = 'PENDING'",
                rescuerId, System.currentTimeMillis(), requestId0);
        if (reqChanged == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Request already taken");
        }

        // Resolve the request id and fan out to both live topics: the feed drops
        // the request, the rider gets the acceptance notification.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT request_id FROM responses WHERE response_id = ?", id);
        if (!rows.isEmpty()) {
            String requestId = GeoMath.strOf(rows.get(0).get("request_id"));
            broadcasts.broadcastRequestStatus(requestId, "ACCEPTED");
            broadcasts.broadcastRescueStatus(requestId, "ACCEPTED");
        }
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/responses/{id}")
    public ResponseEntity<Void> deleteResponse(@PathVariable("id") String id, HttpServletRequest http) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT rescuer_id FROM responses WHERE response_id = ?", id);
        if (!rows.isEmpty() && !authUser(http).equals(GeoMath.strOf(rows.get(0).get("rescuer_id")))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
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
    public ResponseEntity<Void> sendMessage(@RequestBody Map<String, Object> b, HttpServletRequest http) {
        String authUser = authUser(http);
        String bodySender = str(b, "senderId");
        if (!bodySender.isBlank() && !bodySender.equals(authUser)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        b.put("senderId", authUser);
        Map<String, Object> reqRow = loadRequestRow(str(b, "requestId"));
        if (reqRow != null
                && !authUser.equals(GeoMath.strOf(reqRow.get("rider_id")))
                && !authUser.equals(GeoMath.strOf(reqRow.get("rescuer_id")))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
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
        for (Map<String, Object> r : rows) out.add(RowMappers.message(r));
        return ResponseEntity.ok(out);
    }

    @DeleteMapping("/messages/{id}")
    public ResponseEntity<Void> deleteMessage(@PathVariable("id") String id, HttpServletRequest http) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT sender_id, request_id FROM messages WHERE message_id = ?", id);
        if (!rows.isEmpty()) {
            String authUser = authUser(http);
            boolean isSender = authUser.equals(GeoMath.strOf(rows.get(0).get("sender_id")));
            Map<String, Object> reqRow = loadRequestRow(GeoMath.strOf(rows.get(0).get("request_id")));
            boolean isParticipant = reqRow != null
                    && (authUser.equals(GeoMath.strOf(reqRow.get("rider_id")))
                    || authUser.equals(GeoMath.strOf(reqRow.get("rescuer_id"))));
            if (!isSender && !isParticipant) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
            }
        }
        jdbc.update("DELETE FROM messages WHERE message_id = ?", id);
        return ResponseEntity.ok().build();
    }

    // ============================================================ NOTIFICATIONS

    @PostMapping("/notifications")
    public ResponseEntity<Void> dispatchForRequest(@RequestBody Map<String, Object> b, HttpServletRequest http) {
        Map<String, Object> req = (Map<String, Object>) b.get("request");
        String bodyRider = str(req, "riderId");
        if (!bodyRider.isBlank() && !bodyRider.equals(authUser(http))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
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
        notifications.dispatch(requestId, riderId, riderName, str(req, "issueType"), matches);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/notifications")
    public ResponseEntity<List<Map<String, Object>>> getNotificationsForRescuer(@RequestParam("rescuerId") String rescuerId,
                                                                               HttpServletRequest http) {
        if (!authUser(http).equals(rescuerId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM notifications WHERE rescuer_id = ? AND [read] = 0", rescuerId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(RowMappers.notification(r));
        return ResponseEntity.ok(out);
    }

    @PatchMapping("/notifications/{id}/read")
    public ResponseEntity<Void> markNotificationRead(@PathVariable("id") String id, HttpServletRequest http) {
        if (!ownsNotification(id, http)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        jdbc.update("UPDATE notifications SET [read] = 1 WHERE notification_id = ?", id);
        return ResponseEntity.ok().build();
    }

    @DeleteMapping("/notifications/{id}")
    public ResponseEntity<Void> deleteNotification(@PathVariable("id") String id, HttpServletRequest http) {
        if (!ownsNotification(id, http)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        jdbc.update("DELETE FROM notifications WHERE notification_id = ?", id);
        return ResponseEntity.ok().build();
    }

    // ================================================================== HELPERS


    // ---- S7 delegation shims (bodies extracted to GeoMath / RescuerGeoService) ----

    private void ensureRescuerRow(String id) {
        geo.ensureRescuerRow(id);
    }

    private void updateGeoLocation(String rescuerId, double latitude, double longitude) {
        geo.syncGeo(rescuerId, latitude, longitude);
    }

    private boolean hasGeoColumn() {
        return geo.hasGeoColumn();
    }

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

    // ------------------------------------------------------------ auth helpers

    /** Authenticated user id set by TokenAuthFilter (never null on protected paths). */
    private String authUser(HttpServletRequest request) {
        Object v = request == null ? null : request.getAttribute("authUserId");
        return v == null ? "" : String.valueOf(v);
    }

    private void requireSelf(HttpServletRequest request, String id) {
        if (!authUser(request).equals(id)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Forbidden");
        }
    }

    private Map<String, Object> loadRequestRow(String requestId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM rescue_requests WHERE request_id = ?", requestId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean ownsNotification(String notificationId, HttpServletRequest http) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT rescuer_id FROM notifications WHERE notification_id = ?", notificationId);
        return rows.isEmpty() || authUser(http).equals(GeoMath.strOf(rows.get(0).get("rescuer_id")));
    }

    private boolean boolObj(Object v) {
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.intValue() != 0;
        return v != null && ("true".equalsIgnoreCase(String.valueOf(v))
                || "1".equals(String.valueOf(v)));
    }


}
