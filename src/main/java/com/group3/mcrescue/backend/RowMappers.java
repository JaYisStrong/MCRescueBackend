package com.group3.mcrescue.backend;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** SQL row -> API map conversions. Extracted from McRescueApiController (S7). */
public final class RowMappers {

    private static final ObjectMapper objectMapper = new ObjectMapper();

    private RowMappers() {
    }

    public static String jsonArr(Object v) {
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

    public static List<String> strList(Object v) {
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

    public static Map<String, Object> user(Map<String, Object> r) {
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

    public static Map<String, Object> rescuer(Map<String, Object> r) {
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

    public static Map<String, Object> request(Map<String, Object> r) {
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

    public static Map<String, Object> response(Map<String, Object> r) {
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

    public static Map<String, Object> message(Map<String, Object> r) {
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

    public static Map<String, Object> notification(Map<String, Object> r) {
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
