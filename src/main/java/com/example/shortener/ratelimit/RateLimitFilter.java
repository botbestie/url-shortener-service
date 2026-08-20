package com.example.shortener.ratelimit;

import com.example.shortener.common.config.AppProperties;
import com.example.shortener.common.exception.ErrorCode;
import com.example.shortener.common.exception.ErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Registered manually in SecurityConfig (addFilterAfter the JWT
 * authentication filter) rather than picked up as a @Component - it needs
 * to run after the SecurityContext is populated so authenticated requests
 * can be throttled per JWT subject, while everything else (including the
 * public redirect endpoint) is throttled per client IP. A @Component here
 * would additionally be auto-registered as a plain servlet filter ahead of
 * the whole security chain, running the check twice with the wrong key on
 * the first pass.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final String REMAINING_HEADER = "X-RateLimit-Remaining";
    private static final String RETRY_AFTER_HEADER = "Retry-After";

    private final RateLimitService rateLimitService;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RateLimitService rateLimitService, AppProperties appProperties, ObjectMapper objectMapper) {
        this.rateLimitService = rateLimitService;
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        String key;
        int limitPerMinute;
        if (authentication instanceof JwtAuthenticationToken jwtAuth) {
            key = "user:" + jwtAuth.getToken().getSubject();
            limitPerMinute = appProperties.rateLimit().authenticatedPerMinute();
        } else {
            key = "ip:" + clientIp(request);
            limitPerMinute = appProperties.rateLimit().anonymousPerMinute();
        }

        RateLimitResult result = rateLimitService.checkAndIncrement(key, limitPerMinute);
        if (result.allowed()) {
            response.setHeader(REMAINING_HEADER, String.valueOf(result.remaining()));
            filterChain.doFilter(request, response);
            return;
        }

        response.setStatus(ErrorCode.RATE_LIMIT_EXCEEDED.getHttpStatus().value());
        response.setHeader(RETRY_AFTER_HEADER, String.valueOf(result.retryAfterSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ErrorResponse body = ErrorResponse.of(ErrorCode.RATE_LIMIT_EXCEEDED,
                "Rate limit exceeded; retry after " + result.retryAfterSeconds() + "s",
                MDC.get("traceId"), request.getRequestURI());
        objectMapper.writeValue(response.getWriter(), body);
    }

    /**
     * Deliberately does NOT read X-Forwarded-For (or Forwarded): this service is not
     * deployed behind a reverse proxy/load balancer in this prototype (see
     * docker-compose.yml - the app is reached directly), so nothing overwrites or strips
     * a client-supplied X-Forwarded-For header. Trusting it here would let any anonymous
     * caller claim a new IP on every request and bypass the anonymous rate limit entirely.
     * request.getRemoteAddr() is the actual TCP peer and cannot be spoofed by the client.
     * If this service is later deployed behind infrastructure that guarantees the header
     * is set/overwritten by a trusted proxy (not merely passed through), switch to Spring's
     * ForwardedHeaderFilter with an explicit trusted-proxy allowlist rather than reading
     * the raw header here - see docs/risks-and-tradeoffs.md.
     */
    private String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
