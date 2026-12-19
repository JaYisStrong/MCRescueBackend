package com.group3.mcrescue.backend;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Bearer-token authentication for all REST endpoints except auth bootstrap
 * and the STOMP handshake (STOMP auth is hardened separately).
 *
 * Tokens are the rows issued by AuthController into `auth_tokens`; they now
 * expire after {@link #TOKEN_TTL_MS}. On success the authenticated user id
 * and role are exposed as request attributes (`authUserId`, `authRole`) for
 * ownership checks in controllers.
 */
@Component
public class TokenAuthFilter extends OncePerRequestFilter {

    public static final long TOKEN_TTL_MS = 7L * 24 * 60 * 60 * 1000;

    private final JdbcTemplate jdbc;

    public TokenAuthFilter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static boolean isExempt(String path) {
        return path == null
                || path.startsWith("/auth/login")
                || path.startsWith("/auth/register")
                || path.startsWith("/auth/me")
                || path.startsWith("/ws")
                || path.startsWith("/error");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        applySecurityHeaders(response);
        if (isExempt(request.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }
        String token = bearerToken(request);
        if (token == null || token.isBlank()) {
            reject(response);
            return;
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
            reject(response);
            return;
        }
        Map<String, Object> row = rows.get(0);
        long createdAt = row.get("created_at") instanceof Number n ? n.longValue() : 0L;
        if (createdAt <= 0 || System.currentTimeMillis() - createdAt > TOKEN_TTL_MS) {
            jdbc.update("DELETE FROM auth_tokens WHERE token = ?", token);
            reject(response);
            return;
        }
        request.setAttribute("authUserId", String.valueOf(row.get("user_id")));
        Object role = row.get("role");
        request.setAttribute("authRole", role == null ? "" : String.valueOf(role));
        applySecurityHeaders(response);
        chain.doFilter(request, response);
    }

    private static void applySecurityHeaders(HttpServletResponse response) {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Cache-Control", "no-store");
    }

    static String bearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring("Bearer ".length()).trim();
        }
        return null;
    }

    private void reject(HttpServletResponse response) throws IOException {
        applySecurityHeaders(response);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"Unauthorized\"}");
    }
}
