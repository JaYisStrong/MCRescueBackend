package com.group3.mcrescue.backend;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Persists per-rescuer request notifications. Extracted from
 * McRescueApiController.dispatchForRequest (S7); ownership checks stay in
 * the controller.
 */
@Service
public class NotificationDispatchService {

    private final JdbcTemplate jdbc;

    public NotificationDispatchService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void dispatch(String requestId, String riderId, String riderName,
                         String issueType, List<Object> matches) {
        for (Object m : matches) {
            Map<String, Object> match = (Map<String, Object>) m;
            String rescuerId = matchValue(match, "rescuerId");
            Double distanceKm = match.get("distanceKm") instanceof Number ? ((Number) match.get("distanceKm")).doubleValue() : 0.0;
            Double estimatedFee = match.get("estimatedFee") instanceof Number ? ((Number) match.get("estimatedFee")).doubleValue() : 0.0;
            String notificationId = requestId + "_" + rescuerId;
            String body = issueType + " - " + distanceKm + " km away. Estimated " + estimatedFee;
            try {
                jdbc.update(
                        "INSERT INTO notifications (notification_id, request_id, rescuer_id, rider_id, rider_name, title, body, distance_km, estimated_fee, [read], created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                        notificationId, requestId, rescuerId, riderId, riderName, "Rescue request nearby",
                        body, distanceKm, estimatedFee, false, System.currentTimeMillis());
            } catch (DataIntegrityViolationException e) {
                jdbc.update(
                        "UPDATE notifications SET request_id=?, rescuer_id=?, rider_id=?, rider_name=?, title=?, body=?, distance_km=?, estimated_fee=?, created_at=? WHERE notification_id=?",
                        requestId, rescuerId, riderId, riderName, "Rescue request nearby",
                        body, distanceKm, estimatedFee, System.currentTimeMillis(), notificationId);
            }
        }
    }

    private static String matchValue(Map<String, Object> match, String key) {
        Object v = match.get(key);
        return v == null ? "" : String.valueOf(v);
    }
}
