package com.finel.backend.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finel.backend.common.error.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class PublicRateLimitFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(PublicRateLimitFilter.class);
    private final Map<String, Window> windows = new HashMap<>();
    private static final int MAX_ENTRIES = 10_000;
    private static final long WARNING_INTERVAL_MILLIS = 60_000;
    private final AtomicLong nextWarning = new AtomicLong();
    private long requestCount;
    private long earliestExpiry = Long.MAX_VALUE;
    private final ObjectMapper mapper;
    private final Clock clock = Clock.systemUTC();
    private final List<IpAddressMatcher> trustedProxies;

    public PublicRateLimitFilter(ObjectMapper mapper, @Value("${TRUSTED_PROXY_CIDRS:}") String cidrs) {
        this.mapper = mapper;
        this.trustedProxies = cidrs.isBlank() ? List.of() : Arrays.stream(cidrs.split(",", -1))
                .map(String::trim).map(PublicRateLimitFilter::parseCidr).toList();
    }

    private static IpAddressMatcher parseCidr(String cidr) {
        String[] parts = cidr.split("/", -1);
        InetAddress address = parseLiteral(parts[0]);
        if (address == null || parts.length != 2 || !parts[1].matches("[1-9][0-9]{0,2}")
                || Integer.parseInt(parts[1]) > address.getAddress().length * 8
                || (parts[0].contains(":") && address.getAddress().length == 4)) {
            throw new IllegalArgumentException("TRUSTED_PROXY_CIDRS requires IPv4 /1–32 or IPv6 /1–128 literals");
        }
        return new IpAddressMatcher(cidr);
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Rule rule;
        try {
            rule = Rule.match(request);
        } catch (IllegalArgumentException malformedPath) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        if (rule == null) {
            chain.doFilter(request, response);
            return;
        }
        String remoteAddr = bucketAddress(clientIp(request));
        if (!allow(remoteAddr + ':' + rule.path, rule)) {
            long now = clock.millis();
            long next = nextWarning.get();
            if (now >= next && nextWarning.compareAndSet(next, now + WARNING_INTERVAL_MILLIS)) {
                log.warn("public rate limit exceeded: method={} path={} remoteAddrHash={}",
                        request.getMethod(), rule.path, hashRemoteAddr(remoteAddr));
            }
            response.setStatus(429); response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            mapper.writeValue(response.getOutputStream(), new ErrorResponse(false, "RATE_LIMITED", null, "요청이 너무 많습니다. 잠시 후 다시 시도해주세요."));
            return;
        }
        chain.doFilter(request, response);
    }

    private static String bucketAddress(String ip) {
        if (ip.indexOf(':') < 0) return ip;
        int zone = ip.indexOf('%');
        InetAddress address = parseLiteral(zone < 0 ? ip : ip.substring(0, zone));
        if (address == null) return ip;
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) return address.getHostAddress();
        return HexFormat.of().formatHex(bytes, 0, 8) + "/64";
    }

    // Check capacity and insert atomically. Never evict a live login counter to admit a new key.
    private synchronized boolean allow(String key, Rule rule) {
        long now = clock.millis();
        if ((++requestCount % 256 == 0 || windows.size() >= MAX_ENTRIES) && now >= earliestExpiry) {
            windows.values().removeIf(window -> window.expiresAt <= now);
            earliestExpiry = windows.values().stream().mapToLong(Window::expiresAt).min().orElse(Long.MAX_VALUE);
        }
        Window current = windows.get(key);
        if (current == null && windows.size() >= MAX_ENTRIES) return false;
        if (current == null || current.expiresAt <= now) {
            current = new Window(now + rule.windowMillis, 0);
            earliestExpiry = Math.min(earliestExpiry, current.expiresAt);
        }
        if (current.count >= rule.limit) return false;
        windows.put(key, new Window(current.expiresAt, current.count + 1));
        return true;
    }

    String clientIp(HttpServletRequest request) {
        String peer = request.getRemoteAddr();
        if (trustedProxies.isEmpty() || parseLiteral(peer) == null
                || trustedProxies.stream().noneMatch(proxy -> proxy.matches(peer))) return peer;
        // CF identifies the visitor directly. Without it, never infer trust from an appended XFF chain.
        String header = request.getHeader("CF-Connecting-IP") != null ? "CF-Connecting-IP" : "X-Forwarded-For";
        var values = request.getHeaders(header);
        if (!values.hasMoreElements()) return peer;
        InetAddress address = parseLiteral(values.nextElement());
        return address == null || values.hasMoreElements() ? peer : address.getHostAddress();
    }

    private static InetAddress parseLiteral(String value) {
        if (value == null || value.length() > 45
                || !value.matches("(?:(?:0|[1-9][0-9]{0,2})\\.){3}(?:0|[1-9][0-9]{0,2})|[0-9a-fA-F.]*:[0-9a-fA-F:.]*")) {
            return null;
        }
        try {
            return InetAddress.getByName(value);
        } catch (UnknownHostException invalidAddress) {
            return null;
        }
    }

    private static String hashRemoteAddr(String remoteAddr) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(remoteAddr.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(12);
            for (int i = 0; i < 6; i++) hex.append(String.format("%02x", hash[i]));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return "unavailable";
        }
    }

    private enum Rule {
        LOGIN("/api/auth/login", 5, 60_000),
        INQUIRY("/api/inquiries", 3, 600_000);

        final String path;
        final int limit;
        final long windowMillis;
        final PathPatternRequestMatcher matcher;

        Rule(String path, int limit, long windowMillis) {
            this.path = path;
            this.limit = limit;
            this.windowMillis = windowMillis;
            this.matcher = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, path);
        }

        static Rule match(HttpServletRequest request) {
            // Match decoded path segments once, then use the rule's fixed path for the bucket.
            for (Rule rule : values()) {
                if (rule.matcher.matches(request)) return rule;
            }
            return null;
        }
    }

    private record Window(long expiresAt, int count) {}
}
