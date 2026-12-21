package com.finel.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@ExtendWith(OutputCaptureExtension.class)
class PublicRateLimitCapacityTest {
    private final PublicRateLimitFilter filter = new PublicRateLimitFilter(new ObjectMapper(), "192.0.2.1/32");

    private int post(String cfIp, String path) throws Exception {
        var request = new MockHttpServletRequest("POST", path);
        request.setRemoteAddr("192.0.2.1");
        request.addHeader("CF-Connecting-IP", cfIp);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    private int inquiry(String ip) throws Exception {
        return post(ip, "/api/inquiries");
    }

    @Test void aSinglePrefixCannotExhaustCapacity(CapturedOutput output) throws Exception {
        for (int i = 0; i < 10_300; i++) {
            assertThat(inquiry("2001:db8:dead::" + Integer.toHexString(i))).isEqualTo(i < 3 ? 200 : 429);
        }
        for (String visitor : new String[]{"198.51.100.200", "2001:db8:dead:1::"}) {
            assertThat(inquiry(visitor)).isEqualTo(200);
            assertThat(post(visitor, "/api/auth/login")).isEqualTo(200);
        }
        assertThat(output.getAll()).containsOnlyOnce("public rate limit exceeded").doesNotContain("2001:db8:");
    }

    @ParameterizedTest
    @CsvSource({
            "2001:db8:0:1::,2001:db8:0:1:ffff:ffff:ffff:ffff,2001:db8:0:2::",
            "2001:0DB8:ABCD:0000:0000:0000:0000:0001,2001:db8:abcd::2,2001:db8:abcd:1::",
            "::ffff:198.51.100.1,198.51.100.1,198.51.100.2",
            "::1,0:0:0:0:0:0:0:1,::ffff:127.0.0.1",
            "fe80::1,FE80::ffff,fe80:0:0:1::"
    })
    void sharesOnlyTheExpectedBucket(String first, String same, String different) throws Exception {
        for (int i = 0; i < 3; i++) assertThat(inquiry(first)).isEqualTo(200);
        assertThat(inquiry(same)).isEqualTo(429);
        assertThat(inquiry(different)).isEqualTo(200);
        for (int i = 0; i < 5; i++) assertThat(post(first, "/api/auth/login")).isEqualTo(200);
        assertThat(post(same, "/api/auth/login")).isEqualTo(429);
        assertThat(post(different, "/api/auth/login")).isEqualTo(200);
    }

    @Test void fullStorePreservesLiveCountersAndRejectsNewKeys() throws Exception {
        var clock = org.mockito.Mockito.mock(java.time.Clock.class);
        org.springframework.test.util.ReflectionTestUtils.setField(filter, "clock", clock);
        org.mockito.Mockito.when(clock.millis()).thenReturn(1_000L);
        for (int i = 0; i < 5; i++) assertThat(post("192.0.2.5", "/api/auth/login")).isEqualTo(200);
        for (int i = 0; i < 9_999; i++) {
            assertThat(inquiry("10.0." + (i / 256) + "." + (i % 256))).isEqualTo(200);
        }
        assertThat(inquiry("192.0.2.9")).isEqualTo(429);
        assertThat(post("192.0.2.5", "/api/auth/login")).isEqualTo(429);
        assertThat(inquiry("10.0.0.0")).isEqualTo(200);
        org.mockito.Mockito.when(clock.millis()).thenReturn(61_000L);
        assertThat(inquiry("192.0.2.9")).isEqualTo(200);
        assertThat(inquiry("192.0.2.10")).isEqualTo(429);
        org.mockito.Mockito.when(clock.millis()).thenReturn(601_000L);
        assertThat(inquiry("192.0.2.10")).isEqualTo(200);
    }
}
