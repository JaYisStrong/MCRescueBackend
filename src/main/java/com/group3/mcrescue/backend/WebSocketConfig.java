package com.group3.mcrescue.backend;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * STOMP-over-WebSocket configuration for live rescue tracking.
 *
 * <p>Android connects with a plain OkHttp {@code WebSocket} to
 * {@code ws://<host>:8080/ws}. Topics published by the backend:</p>
 *
 * <pre>
 *   /topic/rescue/{requestId}  -> live rescuer coordinates + ETA for that rescue
 * </pre>
 *
 * <p>Client to server destinations:</p>
 *
 * <pre>
 *   /app/rescue/{requestId}/location  -> a rescuer pushes a GPS ping
 * </pre>
 *
 * No SockJS fallback is registered on purpose: the Android client speaks raw
 * STOMP frames, which keeps the payload tiny and the phone battery happy.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws").setAllowedOriginPatterns("*");
    }

    private final JdbcTemplate jdbc;

    public WebSocketConfig(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new StompAuthInterceptor(jdbc));
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic")
                .setHeartbeatValue(new long[]{10_000, 10_000})
                .setTaskScheduler(heartbeatScheduler());
        registry.setApplicationDestinationPrefixes("/app");
    }

    /**
     * The simple broker needs a scheduler to emit heartbeats. A single thread is
     * enough: it only writes a newline every 10 seconds per open session.
     */
    @Bean
    public ThreadPoolTaskScheduler heartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ws-heartbeat-");
        scheduler.setDaemon(true);
        return scheduler;
    }
}
