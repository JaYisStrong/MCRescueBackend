package com.group3.mcrescue.backend;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;

import java.security.Principal;
import java.util.List;
import java.util.Map;

/**
 * Authenticates STOMP sessions and authorizes topic access.
 *
 * CONNECT must carry `Authorization: Bearer <token>` (validated against
 * `auth_tokens`, 7-day TTL — same rule as TokenAuthFilter). SUBSCRIBE/SEND
 * are then restricted to the rescue's participants: the owning rider or the
 * assigned rescuer. `/topic/requests.live` additionally requires the
 * RESCUER role. Denied frames return null, which disconnects/drops them.
 */
public class StompAuthInterceptor implements ChannelInterceptor {

    /** preSend sees the raw frame body, so SEND authorization parses the JSON itself. */
    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private static final Logger log = LoggerFactory.getLogger(StompAuthInterceptor.class);

    private final JdbcTemplate jdbc;

    /** userId -> role captured at CONNECT (session attributes don't survive frame re-wraps). */
    private final java.util.Map<String, String> rolesByUser = new java.util.concurrent.ConcurrentHashMap<>();

    public StompAuthInterceptor(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(message);
        StompCommand command = accessor.getCommand();
        if (command == null) {
            return message;
        }
        return switch (command) {
            case CONNECT -> onConnect(accessor, message);
            case SUBSCRIBE -> canSubscribe(accessor) ? message : deny(accessor, "subscribe");
            case SEND -> canSend(accessor, message.getPayload()) ? message : deny(accessor, "send");
            default -> message;
        };
    }

    private Message<?> onConnect(StompHeaderAccessor accessor, Message<?> message) {
        String token = accessor.getFirstNativeHeader("Authorization");
        if (token != null && token.startsWith("Bearer ")) {
            token = token.substring("Bearer ".length()).trim();
        }
        if (token == null || token.isBlank()) {
            log.warn("STOMP CONNECT rejected: missing Authorization header");
            return null;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT t.user_id AS user_id, t.created_at AS created_at, "
                        + "COALESCE(u.role, a.role) AS role "
                        + "FROM auth_tokens t "
                        + "LEFT JOIN users u ON u.user_id = t.user_id "
                        + "LEFT JOIN auth_users a ON a.user_id = t.user_id "
                        + "WHERE t.token = ?",
                token);
        if (rows.isEmpty()) {
            log.warn("STOMP CONNECT rejected: invalid token");
            return null;
        }
        Map<String, Object> row = rows.get(0);
        long createdAt = row.get("created_at") instanceof Number n ? n.longValue() : 0L;
        if (createdAt <= 0 || System.currentTimeMillis() - createdAt > TokenAuthFilter.TOKEN_TTL_MS) {
            jdbc.update("DELETE FROM auth_tokens WHERE token = ?", token);
            log.warn("STOMP CONNECT rejected: expired token");
            return null;
        }
        String userId = String.valueOf(row.get("user_id"));
        String role = row.get("role") == null ? "" : String.valueOf(row.get("role"));
        accessor.setUser(() -> userId);
        rolesByUser.put(userId, role);
        if (accessor.getSessionAttributes() != null) {
            accessor.getSessionAttributes().put("authRole", role);
            accessor.getSessionAttributes().put("authUserId", userId);
        }
        // setUser() only mutates the accessor; the frame must be rebuilt from
        // the accessor headers or the Principal is lost and later SUBSCRIBE /
        // SEND frames arrive with user=null and are denied.
        return MessageBuilder.createMessage(message.getPayload(), accessor.getMessageHeaders());
    }

    private boolean canSubscribe(StompHeaderAccessor accessor) {
        String user = userOf(accessor);
        String dest = accessor.getDestination();
        if (user == null || dest == null) return false;
        if ("/topic/requests.live".equals(dest)) {
            return "RESCUER".equalsIgnoreCase(roleOf(accessor));
        }
        String requestId = requestIdFromTopic(dest);
        return requestId != null && isParticipant(requestId, user);
    }

    private boolean canSend(StompHeaderAccessor accessor, Object payload) {
        String user = userOf(accessor);
        String dest = accessor.getDestination();
        if (user == null || dest == null) return false;
        if (dest.startsWith("/app/rescue/") && dest.endsWith("/location")) {
            String requestId = dest.substring("/app/rescue/".length(),
                    dest.length() - "/location".length());
            return isAssignedRescuer(requestId, user);
        }
        if (dest.startsWith("/app/rescue/") && dest.endsWith(".rider")) {
            String requestId = dest.substring("/app/rescue/".length(),
                    dest.length() - ".rider".length());
            return isRequestRider(requestId, user);
        }
        return switch (dest) {
            case "/app/rescuer.location" -> {
                String rid = payloadField(payload, "requestId");
                String rescuer = payloadField(payload, "rescuerId");
                yield rid != null && user.equals(rescuer) && isAssignedRescuer(rid, user);
            }
            case "/app/rider.location" -> {
                String rid = payloadField(payload, "requestId");
                yield rid != null && isRequestRider(rid, user);
            }
            case "/app/rescue.chat" -> {
                String rid = payloadField(payload, "requestId");
                String sender = payloadField(payload, "senderId");
                yield rid != null && isParticipant(rid, user)
                        && (sender == null || sender.isBlank() || sender.equals(user));
            }
            default -> false;
        };
    }

    private Message<?> deny(StompHeaderAccessor accessor, String what) {
        log.warn("STOMP {} denied for user={} dest={}", what, userOf(accessor), accessor.getDestination());
        return null;
    }

    private static String userOf(StompHeaderAccessor accessor) {
        Principal p = accessor.getUser();
        if (p != null) return p.getName();
        Object u = accessor.getSessionAttributes() == null
                ? null : accessor.getSessionAttributes().get("authUserId");
        return u == null ? null : String.valueOf(u);
    }

    private String roleOf(StompHeaderAccessor accessor) {
        String user = userOf(accessor);
        if (user != null && rolesByUser.containsKey(user)) {
            return rolesByUser.get(user);
        }
        if (accessor.getSessionAttributes() == null) return "";
        Object r = accessor.getSessionAttributes().get("authRole");
        return r == null ? "" : String.valueOf(r);
    }

    static String requestIdFromTopic(String dest) {
        String prefix = "/topic/rescue.";
        String prefixSlash = "/topic/rescue/";
        String rest = null;
        if (dest.startsWith(prefix)) rest = dest.substring(prefix.length());
        else if (dest.startsWith(prefixSlash)) rest = dest.substring(prefixSlash.length());
        if (rest == null || rest.isBlank()) return null;
        int dot = rest.indexOf('.');
        return dot >= 0 ? rest.substring(0, dot) : rest;
    }

    private boolean isParticipant(String requestId, String userId) {
        return isRequestRider(requestId, userId) || isAssignedRescuer(requestId, userId);
    }

    private boolean isAssignedRescuer(String requestId, String userId) {
        return matchesColumn(requestId, "rescuer_id", userId);
    }

    private boolean isRequestRider(String requestId, String userId) {
        return matchesColumn(requestId, "rider_id", userId);
    }

    private boolean matchesColumn(String requestId, String column, String userId) {
        if (requestId == null || requestId.isBlank() || userId == null || userId.isBlank()) return false;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT " + column + " AS v FROM rescue_requests WHERE request_id = ?", requestId);
        return !rows.isEmpty() && userId.equals(String.valueOf(rows.get(0).get("v")));
    }

    private static String payloadField(Object payload, String field) {
        if (payload == null) return null;
        try {
            // At the inbound channel the payload is still the raw STOMP body.
            Map<?, ?> decoded = null;
            if (payload instanceof Map<?, ?> map) {
                decoded = map;
            } else if (payload instanceof byte[] raw) {
                decoded = MAPPER.readValue(raw, Map.class);
            } else if (payload instanceof String s && s.trim().startsWith("{")) {
                decoded = MAPPER.readValue(s, Map.class);
            }
            if (decoded != null) {
                Object v = decoded.get(field);
                return v == null ? null : String.valueOf(v);
            }
            Object v = payload.getClass()
                    .getMethod("get" + Character.toUpperCase(field.charAt(0)) + field.substring(1))
                    .invoke(payload);
            return v == null ? null : String.valueOf(v);
        } catch (Exception e) {
            return null;
        }
    }
}
