package com.group3.mcrescue.backend;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class TokenAuthFilterTest {

    private MockHttpServletRequest request(String uri, String bearer) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", uri);
        req.setRequestURI(uri);
        if (bearer != null) {
            req.addHeader("Authorization", "Bearer " + bearer);
        }
        return req;
    }

    @Test
    void missingTokenIsRejected() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TokenAuthFilter filter = new TokenAuthFilter(jdbc);
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request("/requests/pending", null), res, chain);

        assertEquals(401, res.getStatus());
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void freshTokenPassesAndSetsAttributes() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), anyString()))
                .thenReturn(List.of(Map.of(
                        "user_id", "usr_1",
                        "created_at", System.currentTimeMillis(),
                        "role", "RIDER")));
        TokenAuthFilter filter = new TokenAuthFilter(jdbc);
        MockHttpServletRequest req = request("/requests/pending", "tok-123");
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(req, res, chain);

        verify(chain).doFilter(any(), any());
        assertEquals("usr_1", req.getAttribute("authUserId"));
        assertEquals("RIDER", req.getAttribute("authRole"));
        assertEquals(200, res.getStatus());
    }

    @Test
    void expiredTokenIsRejectedAndDeleted() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        long eightDaysAgo = System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000;
        when(jdbc.queryForList(anyString(), anyString()))
                .thenReturn(List.of(Map.of(
                        "user_id", "usr_1",
                        "created_at", eightDaysAgo,
                        "role", "RIDER")));
        TokenAuthFilter filter = new TokenAuthFilter(jdbc);
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request("/requests/pending", "tok-old"), res, chain);

        assertEquals(401, res.getStatus());
        verify(chain, never()).doFilter(any(), any());
        verify(jdbc).update(contains("DELETE FROM auth_tokens"), eq("tok-old"));
    }

    @Test
    void loginEndpointIsExempt() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TokenAuthFilter filter = new TokenAuthFilter(jdbc);
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request("/auth/login", null), res, chain);

        verify(chain).doFilter(any(), any());
        verifyNoInteractions(jdbc);
    }
}
