package com.group3.mcrescue.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Draft auth endpoints for the MCRescueApp backend (see
 * AUTH_PUSH_PLAN.md in the Android project).
 *
 * Backed by the `auth_users` and `auth_tokens` tables.
 */
@RestController
public class AuthController {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();

    /** Brute-force throttle: 5 failed logins / minute per IP+email; 10 registers / minute per IP. */
    private final LoginRateLimiter loginLimiter = new LoginRateLimiter(5, 60_000);
    private final LoginRateLimiter registerLimiter = new LoginRateLimiter(10, 60_000);

    private static String clientIp(jakarta.servlet.http.HttpServletRequest http) {
        if (http == null) return "unknown";
        String forwarded = http.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return http.getRemoteAddr();
    }

    private final JdbcTemplate jdbc;

    public AuthController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // =========================================================== REGISTER

    @PostMapping("/auth/register")
    public ResponseEntity<Map<String, Object>> register(@RequestBody Map<String, Object> b,
                                                        jakarta.servlet.http.HttpServletRequest http) {
        String regKey = "reg|" + clientIp(http);
        if (registerLimiter.tooManyAttempts(regKey, System.currentTimeMillis())) {
            return ResponseEntity.status(429).body(errorBody("Too many attempts. Try again later."));
        }
        registerLimiter.recordFailure(regKey, System.currentTimeMillis());
        String email = str(b, "email");
        String password = str(b, "password");
        String role = str(b, "role");
        String userId = str(b, "userId");
        if (userId == null || userId.isEmpty()) {
            userId = "usr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        }

        String fullName = str(b, "fullName");
        if (fullName == null || fullName.isEmpty()) {
            fullName = email;
        }

        try {
            jdbc.update(
                    "INSERT INTO auth_users (user_id, auth_provider, auth_id, password_hash, email, role, created_at) VALUES (?,?,?,?,?,?,?)",
                    userId, "LOCAL", email, ENCODER.encode(password), email, role, System.currentTimeMillis());
        } catch (DataIntegrityViolationException e) {
            return ResponseEntity.status(409).body(errorBody("Email already registered"));
        }

        try {
            jdbc.update(
                    "INSERT INTO users (user_id, full_name, contact_number, email, motorcycle_model, plate_number, role, device_token, created_at) VALUES (?,?,?,?,?,?,?,?,?)",
                    userId, fullName, str(b, "contactNumber"), email, str(b, "motorcycleModel"),
                    str(b, "plateNumber"), role, str(b, "deviceToken"), System.currentTimeMillis());
        } catch (DataIntegrityViolationException e) {
            // Profile row already exists; just ensure the auth row is present.
        }

        String token = createToken(userId);

        Map<String, Object> user = userMap(userId);
        user.put("token", token);

        return ResponseEntity.ok(user);
    }

    // =============================================================== LOGIN

    @PostMapping("/auth/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, Object> b,
                                                     jakarta.servlet.http.HttpServletRequest http) {
        String email = str(b, "email");
        String password = str(b, "password");
        String loginKey = "login|" + clientIp(http) + "|" + email.toLowerCase();
        if (loginLimiter.tooManyAttempts(loginKey, System.currentTimeMillis())) {
            return ResponseEntity.status(429).body(errorBody("Too many attempts. Try again later."));
        }

        java.util.List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM auth_users WHERE auth_id = ?", email);
        if (rows.isEmpty()) {
            loginLimiter.recordFailure(loginKey, System.currentTimeMillis());
            return ResponseEntity.status(401).body(errorBody("Invalid credentials"));
        }
        Map<String, Object> auth = rows.get(0);
        String hash = auth.get("password_hash") == null ? "" : String.valueOf(auth.get("password_hash"));
        if (!ENCODER.matches(password, hash)) {
            loginLimiter.recordFailure(loginKey, System.currentTimeMillis());
            return ResponseEntity.status(401).body(errorBody("Invalid credentials"));
        }
        loginLimiter.clear(loginKey);

        String userId = String.valueOf(auth.get("user_id"));
        String token = createToken(userId);

        Map<String, Object> user = userMap(userId);
        user.put("token", token);

        return ResponseEntity.ok(user);
    }

    // ================================================================= ME

    @GetMapping("/auth/me")
    public ResponseEntity<Map<String, Object>> me(@RequestParam("token") String token) {
        java.util.List<Map<String, Object>> tokens = jdbc.queryForList(
                "SELECT * FROM auth_tokens WHERE token = ?", token);
        if (tokens.isEmpty()) {
            return ResponseEntity.status(401).body(errorBody("Invalid token"));
        }
        Object createdRaw = tokens.get(0).get("created_at");
        long createdAt = createdRaw instanceof Number n ? n.longValue() : 0L;
        if (createdAt <= 0 || System.currentTimeMillis() - createdAt > TokenAuthFilter.TOKEN_TTL_MS) {
            jdbc.update("DELETE FROM auth_tokens WHERE token = ?", token);
            return ResponseEntity.status(401).body(errorBody("Invalid token"));
        }
        String userId = String.valueOf(tokens.get(0).get("user_id"));
        Map<String, Object> user = userMap(userId);
        user.put("token", token);
        return ResponseEntity.ok(user);
    }

    // ================================================================ LOGOUT

    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(@RequestBody Map<String, Object> b) {
        jdbc.update("DELETE FROM auth_tokens WHERE token = ?", str(b, "token"));
        return ResponseEntity.ok().build();
    }

    // ================================================================= HELPERS

    private String createToken(String userId) {
        String token = UUID.randomUUID().toString();
        jdbc.update(
                "INSERT INTO auth_tokens (token, user_id, created_at) VALUES (?,?,?)",
                token, userId, System.currentTimeMillis());
        return token;
    }

    private Map<String, Object> errorBody(String message) {
        Map<String, Object> out = new HashMap<>();
        out.put("error", message);
        return out;
    }

    private String str(Map<String, Object> b, String k) {
        Object v = b == null ? null : b.get(k);
        return v == null ? "" : String.valueOf(v);
    }

    private Map<String, Object> userMap(String userId) {
        java.util.List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM users WHERE user_id = ?", userId);
        if (rows.isEmpty()) {
            Map<String, Object> out = new HashMap<>();
            out.put("userId", userId);
            out.put("fullName", "");
            out.put("contactNumber", "");
            out.put("email", "");
            out.put("motorcycleModel", "");
            out.put("plateNumber", "");
            out.put("role", "RIDER");
            out.put("deviceToken", "");
            out.put("createdAt", System.currentTimeMillis());
            return out;
        }
        Map<String, Object> r = rows.get(0);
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
}
