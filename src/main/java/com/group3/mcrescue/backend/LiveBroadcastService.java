package com.group3.mcrescue.backend;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.group3.mcrescue.backend.GeoMath.*;

/** Fan-out of live-feed / per-request STOMP events. Extracted from McRescueApiController (S7). */
@Service
public class LiveBroadcastService {

    private final JdbcTemplate jdbc;
    private final SimpMessagingTemplate messaging;

    public LiveBroadcastService(JdbcTemplate jdbc, SimpMessagingTemplate messaging) {
        this.jdbc = jdbc;
        this.messaging = messaging;
    }

    /**
     * Publishes a new request (or a status change) to the rescuer live feed.
     * Every online rescuer subscribed to /topic/requests.live receives this
     * immediately, so no polling is needed for the incoming-request pop-up.
     */
    public void broadcastRequestEvent(String type, String requestId, Map<String, Object> request) {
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
    public void broadcastRequestStatus(String requestId, String status) {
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
    public void broadcastRescueStatus(String requestId, String status) {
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

    public void broadcastAvailableRescuers() {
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
}
