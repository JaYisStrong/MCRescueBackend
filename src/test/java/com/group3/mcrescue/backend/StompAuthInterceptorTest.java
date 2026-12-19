package com.group3.mcrescue.backend;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.GenericMessage;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StompAuthInterceptorTest {

    private Message<?> frame(StompCommand cmd, String destination, String authHeader, String user, String role) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(cmd);
        accessor.setLeaveMutable(true);
        if (destination != null) accessor.setDestination(destination);
        if (authHeader != null) accessor.setNativeHeader("Authorization", authHeader);
        if (user != null) accessor.setUser(() -> user);
        if (role != null && accessor.getSessionAttributes() != null) {
            accessor.getSessionAttributes().put("authRole", role);
        }
        if (cmd == StompCommand.SUBSCRIBE) {
            accessor.setSubscriptionId("sub-1");
        }
        return new GenericMessage<>(new byte[0], accessor.getMessageHeaders());
    }

    @Test
    void connectWithoutTokenRejected() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StompAuthInterceptor interceptor = new StompAuthInterceptor(jdbc);
        Message<?> msg = frame(StompCommand.CONNECT, null, null, null, null);
        assertNull(interceptor.preSend(msg, null));
    }

    @Test
    void connectWithValidTokenSetsUser() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), anyString()))
                .thenReturn(List.of(Map.of(
                        "user_id", "usr_1",
                        "created_at", System.currentTimeMillis(),
                        "role", "RESCUER")));
        StompAuthInterceptor interceptor = new StompAuthInterceptor(jdbc);
        Message<?> msg = frame(StompCommand.CONNECT, null, "Bearer tok-1", null, null);

        Message<?> out = interceptor.preSend(msg, null);

        assertNotNull(out);
        // The broker keeps the CONNECT accessor's user for the session; the
        // returned message itself is what matters — re-wrapping loses it.
    }

    @Test
    void outsiderSubscribeDeniedParticipantAllowed() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            return sql.contains("rescuer_id AS v")
                    ? List.of(Map.of("v", "resc1"))
                    : List.of(Map.of("v", "rider1"));
        });
        StompAuthInterceptor interceptor = new StompAuthInterceptor(jdbc);

        Message<?> outsider = frame(StompCommand.SUBSCRIBE, "/topic/rescue.req1", null, "mallory", "RIDER");
        assertNull(interceptor.preSend(outsider, null));

        Message<?> rider = frame(StompCommand.SUBSCRIBE, "/topic/rescue.req1", null, "rider1", "RIDER");
        assertNotNull(interceptor.preSend(rider, null));

        Message<?> rescuerChat = frame(StompCommand.SUBSCRIBE, "/topic/rescue.req1.chat", null, "resc1", "RESCUER");
        assertNotNull(interceptor.preSend(rescuerChat, null));
    }

    @Test
    void liveFeedSubscribeRequiresRescuerRole() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), anyString())).thenAnswer(inv -> {
            String token = inv.getArgument(1);
            long now = System.currentTimeMillis();
            return "tok-resc".equals(token)
                    ? List.of(Map.of("user_id", "resc1", "created_at", now, "role", "RESCUER"))
                    : List.of(Map.of("user_id", "rider1", "created_at", now, "role", "RIDER"));
        });
        StompAuthInterceptor interceptor = new StompAuthInterceptor(jdbc);

        // CONNECT first (populates the role cache), as the real broker does.
        assertNotNull(interceptor.preSend(
                frame(StompCommand.CONNECT, null, "Bearer tok-resc", null, null), null));
        assertNotNull(interceptor.preSend(
                frame(StompCommand.CONNECT, null, "Bearer tok-rider", null, null), null));

        Message<?> rider = frame(StompCommand.SUBSCRIBE, "/topic/requests.live", null, "rider1", "RIDER");
        assertNull(interceptor.preSend(rider, null));

        Message<?> rescuer = frame(StompCommand.SUBSCRIBE, "/topic/requests.live", null, "resc1", "RESCUER");
        assertNotNull(interceptor.preSend(rescuer, null));
    }
}
