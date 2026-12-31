package com.finel.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class CorsConfigTest {

    @Test
    void allowsCredentialedRequestsFromPublicAndAdminOriginsOnly() {
        var source = new CorsConfig().corsConfigurationSource("https://www.example.com,https://admin.example.com");
        var cors = source.getCorsConfiguration(new MockHttpServletRequest("POST", "/api/auth/login"));

        assertThat(cors).isNotNull();
        assertThat(cors.getAllowCredentials()).isTrue();
        assertThat(cors.checkOrigin("https://www.example.com")).isEqualTo("https://www.example.com");
        assertThat(cors.checkOrigin("https://admin.example.com")).isEqualTo("https://admin.example.com");
        assertThat(cors.checkOrigin("https://other.example.com")).isNull();
        assertThat(cors.checkHeaders(List.of("Content-Type", "X-XSRF-TOKEN")))
                .containsExactly("Content-Type", "X-XSRF-TOKEN");
    }
}
