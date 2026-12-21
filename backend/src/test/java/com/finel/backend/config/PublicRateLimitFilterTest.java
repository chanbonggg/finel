package com.finel.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@ExtendWith(OutputCaptureExtension.class)
class PublicRateLimitFilterTest {
    @Test
    void inquiryFourthRequestIsRateLimitedPerClient() throws ServletException, IOException {
        PublicRateLimitFilter filter = new PublicRateLimitFilter(new ObjectMapper(), "");

        for (int i = 0; i < 3; i++) {
            MockHttpServletResponse allowed = invoke(filter, "/api/inquiries", "203.0.113.10");
            assertThat(allowed.getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse blocked = invoke(filter, "/api/inquiries", "203.0.113.10");

        assertThat(blocked.getStatus()).isEqualTo(429);
        assertThat(blocked.getContentAsString()).contains("RATE_LIMITED");
    }

    @Test
    void loginSixthRequestIsRateLimited() throws ServletException, IOException {
        PublicRateLimitFilter filter = new PublicRateLimitFilter(new ObjectMapper(), "");
        for (int i = 0; i < 5; i++) invoke(filter, "/api/auth/login", "203.0.113.11");
        assertThat(invoke(filter, "/api/auth/login", "203.0.113.11").getStatus()).isEqualTo(429);
    }

    @Test
    void untrustedForwardedHeaderCannotBypassInquiryLimit() throws ServletException, IOException {
        PublicRateLimitFilter filter = new PublicRateLimitFilter(new ObjectMapper(), "");
        MockHttpServletResponse last = null;
        for (int i = 0; i < 4; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/inquiries");
            request.setRemoteAddr("203.0.113.12");
            request.addHeader("X-Forwarded-For", "198.51.100." + i);
            last = new MockHttpServletResponse();
            filter.doFilter(request, last, new MockFilterChain());
        }
        assertThat(last.getStatus()).isEqualTo(429);
    }

    @Test
    void rateLimitLogMasksRemoteAddress(CapturedOutput output) throws ServletException, IOException {
        PublicRateLimitFilter filter = new PublicRateLimitFilter(new ObjectMapper(), "");
        for (int i = 0; i < 4; i++) invoke(filter, "/api/inquiries", "203.0.113.99");

        assertThat(output).contains("public rate limit exceeded")
                .contains("remoteAddrHash=")
                .doesNotContain("203.0.113.99");
    }

    private static MockHttpServletResponse invoke(PublicRateLimitFilter filter, String uri, String ip)
            throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void acceptsOnlySingleValidatedAddressesFromConfiguredPeer() {
        var filter = new PublicRateLimitFilter(new ObjectMapper(), "192.0.2.1/32");
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("192.0.2.2");
        request.addHeader("CF-Connecting-IP", "203.0.113.4");
        assertThat(filter.clientIp(request)).isEqualTo("192.0.2.2");
        request.setRemoteAddr("192.0.2.1");
        assertThat(filter.clientIp(request)).isEqualTo("203.0.113.4");
        request.removeHeader("CF-Connecting-IP");
        request.addHeader("X-Forwarded-For", "2001:db8::1");
        assertThat(filter.clientIp(request)).isEqualTo("2001:db8:0:0:0:0:0:1");
        request.addHeader("X-Forwarded-For", "203.0.113.5");
        assertThat(filter.clientIp(request)).isEqualTo("192.0.2.1");
        for (String invalid : new String[]{"host.example", "999.0.0.1", "1.2.3.4, 5.6.7.8", ":::"}) {
            request.removeHeader("X-Forwarded-For");
            request.addHeader("X-Forwarded-For", invalid);
            assertThat(filter.clientIp(request)).isEqualTo("192.0.2.1");
        }
    }
}
