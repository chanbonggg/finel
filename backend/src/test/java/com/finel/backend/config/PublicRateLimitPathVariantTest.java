package com.finel.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class PublicRateLimitPathVariantTest {
    private final PublicRateLimitFilter filter = new PublicRateLimitFilter(new ObjectMapper(), "");

    private int status(String uri) throws Exception {
        var request = new MockHttpServletRequest("POST", uri);
        request.setRemoteAddr("203.0.113.50");
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test void loginVariantsShareOneWindow() throws Exception {
        for (String path : new String[]{"/api/auth/login", "/api/auth/log%69n", "/api/auth/%6cogin",
                "/api/auth/login", "/api/auth/%6Cogin"}) {
            assertThat(status(path)).isEqualTo(200);
        }
        assertThat(status("/api/auth/log%69n")).isEqualTo(429);
        assertThat(status("/api/auth/login")).isEqualTo(429);
        assertThat(status("/api/inquiries")).isEqualTo(200);
    }

    @Test void inquiryVariantsShareOneWindow() throws Exception {
        assertThat(status("/api/inquiri%65s")).isEqualTo(200);
        assertThat(status("/api/inquiries")).isEqualTo(200);
        assertThat(status("/api/inquiri%65s")).isEqualTo(200);
        assertThat(status("/api/inquiries")).isEqualTo(429);
        assertThat(status("/api/inquiri%65s")).isEqualTo(429);
    }
}
