package com.group3.mcrescue.backend;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** Rescuer row upsert + spatial column sync. Extracted from McRescueApiController (S7). */
@Service
public class RescuerGeoService {

    private final JdbcTemplate jdbc;
    private volatile Boolean geoColumnAvailable;

    public RescuerGeoService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void ensureRescuerRow(String id) {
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
                    String uName = GeoMath.strOf(users.get(0).get("full_name"));
                    if (!uName.isBlank()) {
                        name = uName;
                    }
                    contact = GeoMath.strOf(users.get(0).get("contact_number"));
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

    public void syncGeo(String rescuerId, double latitude, double longitude) {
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

    public boolean hasGeoColumn() {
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
}
