package com.finel.backend.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

class PublicRateLimitClientIpTest {
    private static final String PROXY = "192.0.2.2";
    private final PublicRateLimitFilter trusted = new PublicRateLimitFilter(new ObjectMapper(), PROXY + "/32");

    private static MockHttpServletRequest req(String peer, String cf, String... xff) {
        var r = new MockHttpServletRequest();
        r.setRemoteAddr(peer);
        if (cf != null) r.addHeader("CF-Connecting-IP", cf);
        for (String x : xff) r.addHeader("X-Forwarded-For", x);
        return r;
    }

    @Test void blankTrustedProxyIgnoresAllHeaders() {
        var f = new PublicRateLimitFilter(new ObjectMapper(), "");
        assertThat(f.clientIp(req(PROXY, "1.2.3.4", "1.2.3.4"))).isEqualTo(PROXY);
        assertThat(new PublicRateLimitFilter(new ObjectMapper(), "  ").clientIp(req("  ", "1.2.3.4"))).isEqualTo("  ");
    }
    @Test void untrustedPeerHeadersIgnored() {
        assertThat(trusted.clientIp(req("10.0.0.5", "1.2.3.4", "1.2.3.4"))).isEqualTo("10.0.0.5");
        assertThat(trusted.clientIp(req("192.0.2.1", "1.2.3.4"))).isEqualTo("192.0.2.1");
    }
    @Test void trustedPeerHeaderCombinations() {
        assertThat(trusted.clientIp(req(PROXY, "1.2.3.4"))).isEqualTo("1.2.3.4");
        assertThat(trusted.clientIp(req(PROXY, null, "1.2.3.4"))).isEqualTo("1.2.3.4");
        assertThat(trusted.clientIp(req(PROXY, "1.2.3.4", "1.2.3.4"))).isEqualTo("1.2.3.4");
        assertThat(trusted.clientIp(req(PROXY, "1.2.3.4", "5.6.7.8"))).isEqualTo("1.2.3.4");
        assertThat(trusted.clientIp(req(PROXY, "1.2.3.4", "1.2.3.4, 5.6.7.8"))).isEqualTo("1.2.3.4");
        assertThat(trusted.clientIp(req(PROXY, null))).isEqualTo(PROXY);
    }
    @Test void duplicateHeadersRejected() {
        assertThat(trusted.clientIp(req(PROXY, null, "1.2.3.4", "1.2.3.4"))).isEqualTo(PROXY);
        var r = req(PROXY, "1.2.3.4");
        r.addHeader("CF-Connecting-IP", "1.2.3.4");
        assertThat(trusted.clientIp(r)).isEqualTo(PROXY);
    }
    @Test void chainedValueRejected() {
        assertThat(trusted.clientIp(req(PROXY, null, "1.2.3.4, 5.6.7.8"))).isEqualTo(PROXY);
        assertThat(trusted.clientIp(req(PROXY, "1.2.3.4,5.6.7.8"))).isEqualTo(PROXY);
    }
    @Test void overlongValueRejected() {
        assertThat(trusted.clientIp(req(PROXY, "1".repeat(46)))).isEqualTo(PROXY);
        assertThat(trusted.clientIp(req(PROXY, "::" + "0".repeat(44)))).isEqualTo(PROXY);
        assertThat(trusted.clientIp(req(PROXY, "a:".repeat(30) + "1"))).isEqualTo(PROXY);
    }
    @Test void ipv6VariantsNormalizeToSameKey() {
        String canonical = trusted.clientIp(req(PROXY, "2001:db8::1"));
        assertThat(canonical).isEqualTo("2001:db8:0:0:0:0:0:1");
        for (String v : new String[]{"2001:0db8:0000:0000:0000:0000:0000:0001", "2001:DB8::1", "2001:db8:0:0:0:0:0:1", "2001:db8::0:1"}) {
            assertThat(trusted.clientIp(req(PROXY, v))).as(v).isEqualTo(canonical);
        }
        assertThat(trusted.clientIp(req(PROXY, "::1"))).isEqualTo("0:0:0:0:0:0:0:1");
        assertThat(trusted.clientIp(req(PROXY, "0:0:0:0:0:0:0:1"))).isEqualTo("0:0:0:0:0:0:0:1");
    }
    @Test void ipv4MappedIpv6NormalizesToIpv4() {
        assertThat(trusted.clientIp(req(PROXY, "::ffff:1.2.3.4"))).isEqualTo("1.2.3.4");
    }
    @ParameterizedTest
    @ValueSource(strings = {"999.1.1.1", "1.2.3", "1.2.3.4.5", " 1.2.3.4", "1.2.3.4 ", "", "localhost", "example.com",
            "1.2.3.4:80", "[::1]", ":::", "fe80::1%eth0", "1.2.3.4/32", "-1.2.3.4", "0x7f.0.0.1", "1e3.1.1.1", "::g"})
    void invalidValuesFallBackToPeer(String value) {
        assertThat(trusted.clientIp(req(PROXY, value))).as("CF " + value).isEqualTo(PROXY);
        assertThat(trusted.clientIp(req(PROXY, null, value))).as("XFF " + value).isEqualTo(PROXY);
    }
    /** Hostnames must never reach a resolver: the result is the peer, not an address looked up for the name. */
    @Test void hostnameIsNeverResolved() {
        assertThat(trusted.clientIp(req(PROXY, "localhost"))).isEqualTo(PROXY).isNotEqualTo("127.0.0.1");
    }
    @Test void spoofedHeadersCannotEvadeLimitThroughDifferentNotation() throws Exception {
        var filter = new PublicRateLimitFilter(new ObjectMapper(), PROXY + "/32");
        int last = 0;
        String[] variants = {"2001:db8::1", "2001:0db8:0:0:0:0:0:1", "2001:DB8:0:0:0:0:0:1", "2001:db8::0:1"};
        for (String v : variants) {
            var r = new MockHttpServletRequest("POST", "/api/inquiries");
            r.setRemoteAddr(PROXY);
            r.addHeader("CF-Connecting-IP", v);
            var resp = new org.springframework.mock.web.MockHttpServletResponse();
            filter.doFilter(r, resp, new org.springframework.mock.web.MockFilterChain());
            last = resp.getStatus();
        }
        assertThat(last).isEqualTo(429);
    }

    @Test void matchesIpv4AndIpv6PrefixBoundaries() {
        var filter = new PublicRateLimitFilter(new ObjectMapper(), "192.0.2.128/25, 2001:db8::/127, ::1/128");
        for (String peer : new String[]{"192.0.2.128", "192.0.2.255", "2001:db8::", "2001:db8::1", "::1"}) {
            assertThat(filter.clientIp(req(peer, "203.0.113.1"))).as(peer).isEqualTo("203.0.113.1");
        }
        for (String peer : new String[]{"192.0.2.127", "192.0.3.0", "2001:db8::2", "::2"}) {
            assertThat(filter.clientIp(req(peer, "203.0.113.1"))).as(peer).isEqualTo(peer);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0/0", "::/0", "::1/129", "192.0.2.1/33", "localhost/24",
            "192.0.2.1", "1.2.3.4/-1", "999.1.1.1/24", "192.0.2.1/32,", ":::/64", "1.2.3.4/24/1"})
    void invalidCidrFailsAtConstruction(String cidrs) {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new PublicRateLimitFilter(new ObjectMapper(), cidrs))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("TRUSTED_PROXY_CIDRS");
    }
}
