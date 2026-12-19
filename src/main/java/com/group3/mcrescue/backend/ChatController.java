package com.group3.mcrescue.backend;

import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Real-time in-app chat for an accepted rescue (FR-09).
 *
 * <p>The rescuer and rider both subscribe to
 * {@code /topic/rescue.{requestId}.chat} and publish to
 * {@code /app/rescue.chat}. Messages are timestamped, kept in an in-memory
 * history per request (returned by {@code GET /requests/{id}/messages}), and
 * best-effort persisted to the SQL Server {@code messages} table.</p>
 */
@RestController
public class ChatController {

    private static final int MAX_HISTORY = 500;

    private final SimpMessagingTemplate messaging;
    private final JdbcTemplate jdbc;

    /** requestId -> chronological chat history. */
    private final Map<String, List<ChatMessage>> history = new ConcurrentHashMap<>();

    public ChatController(SimpMessagingTemplate messaging, JdbcTemplate jdbc) {
        this.messaging = messaging;
        this.jdbc = jdbc;
    }

    @MessageMapping("/rescue.chat")
    public void onChat(@Payload ChatMessage message) {
        storeAndBroadcast(message);
    }

    /** REST fallback for chat: persists + broadcasts the message just like STOMP. */
    @PostMapping("/requests/{id}/messages")
    public ResponseEntity<ChatMessage> postMessage(
            @PathVariable("id") String requestId,
            @RequestBody ChatMessage message,
            jakarta.servlet.http.HttpServletRequest http
    ) {
        if (message == null) {
            return ResponseEntity.badRequest().build();
        }
        String authUser = http == null ? "" : String.valueOf(http.getAttribute("authUserId"));
        if (authUser.isBlank() || authUser.equals("null")) {
            return ResponseEntity.status(401).build();
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT rider_id, rescuer_id FROM rescue_requests WHERE request_id = ?", requestId);
        if (!rows.isEmpty()) {
            String riderId = String.valueOf(rows.get(0).get("rider_id"));
            String rescuerId = String.valueOf(rows.get(0).get("rescuer_id"));
            if (!authUser.equals(riderId) && !authUser.equals(rescuerId)) {
                return ResponseEntity.status(403).build();
            }
        }
        message.setSenderId(authUser);
        if (message.getRequestId() == null || message.getRequestId().isBlank()) {
            message.setRequestId(requestId);
        }
        storeAndBroadcast(message);
        return ResponseEntity.ok(message);
    }

    private void storeAndBroadcast(ChatMessage message) {
        if (message == null || message.getRequestId() == null || message.getRequestId().isBlank()) {
            return;
        }
        message.normalise();
        String requestId = message.getRequestId();

        List<ChatMessage> list = history.computeIfAbsent(requestId, k -> Collections.synchronizedList(new ArrayList<>()));
        synchronized (list) {
            list.add(message);
            while (list.size() > MAX_HISTORY) {
                list.remove(0);
            }
        }

        // Best-effort persistence - the live stream never waits on SQL Server.
        try {
            jdbc.update(
                    "INSERT INTO messages (message_id, request_id, sender_id, sender_name, text, delivery_state, created_at) "
                            + "VALUES (?,?,?,?,?,?,?)",
                    message.getMessageId(), requestId, nullToEmpty(message.getSenderId()),
                    nullToEmpty(message.getSenderName()), nullToEmpty(message.getMessage()),
                    "SENT", message.getSentAt());
        } catch (Exception ignored) {
            // In-memory history still works if the table is unavailable.
        }

        messaging.convertAndSend("/topic/rescue." + requestId + ".chat", message);
    }

    /** Late-joiner / REST fallback: returns the full chat history for a request. */
    @GetMapping("/requests/{id}/messages")
    public ResponseEntity<List<ChatMessage>> messages(@PathVariable("id") String requestId) {
        List<ChatMessage> list = history.get(requestId);
        if (list == null || list.isEmpty()) {
            return ResponseEntity.ok(loadFromDatabase(requestId));
        }
        synchronized (list) {
            return ResponseEntity.ok(new ArrayList<>(list));
        }
    }

    private List<ChatMessage> loadFromDatabase(String requestId) {
        List<ChatMessage> out = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM messages WHERE request_id = ? ORDER BY created_at ASC", requestId);
            for (Map<String, Object> r : rows) {
                ChatMessage m = new ChatMessage();
                m.setMessageId(str(r.get("message_id")));
                m.setRequestId(requestId);
                m.setSenderId(str(r.get("sender_id")));
                m.setSenderName(str(r.get("sender_name")));
                String text = str(r.get("text"));
                m.setText(text);
                m.setMessage(text);
                m.setCreatedAt(lng(r.get("created_at")));
                m.setSentAt(lng(r.get("created_at")));
                out.add(m);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static long lng(Object v) {
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    private static String nullToEmpty(String v) {
        return v == null ? "" : v;
    }
}
