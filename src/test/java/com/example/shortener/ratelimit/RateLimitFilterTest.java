package com.example.shortener.ratelimit;

import com.example.shortener.common.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Exercises RateLimitFilter directly (not through the full Spring Security
 * chain, see RedirectControllerSecurityTest/UrlControllerSecurityTest for
 * that) - header setting, 429 body shape, and the IP-vs-JWT-subject keying
 * rule are all filter-specific logic that a test of RateLimitService alone
 * (see RateLimitServiceTest) cannot cover.
 */
class RateLimitFilterTest {

    private final RateLimitService rateLimitService = mock(RateLimitService.class);
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final AppProperties appProperties = new AppProperties(
            "https://short.example",
            new AppProperties.ShortCode(7, 3),
            new AppProperties.Jwt("url-shortener-service", 60, "test-secret-value-not-used-in-this-test"),
            new AppProperties.Cors(List.of("http://localhost:3000")),
            new AppProperties.Cache(3_600_000),
            new AppProperties.RateLimit(60, 30));

    private final RateLimitFilter filter = new RateLimitFilter(rateLimitService, appProperties, objectMapper);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anonymousRequestIsKeyedByRemoteAddrAndSetsRemainingHeader() throws Exception {
        when(rateLimitService.checkAndIncrement(eq("ip:127.0.0.1"), eq(30)))
                .thenReturn(RateLimitResult.allowed(29));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/abc1234");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader("X-RateLimit-Remaining")).isEqualTo("29");
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void anonymousRequestIgnoresClientSuppliedXForwardedForHeader() throws Exception {
        // This service isn't behind a reverse proxy in this prototype (see docker-compose.yml),
        // so nothing strips/overwrites a client-supplied X-Forwarded-For header. Trusting it
        // would let a caller spoof a new "IP" on every request and bypass the rate limit -
        // the key must still be derived from the actual TCP peer (remoteAddr), not the header.
        when(rateLimitService.checkAndIncrement(eq("ip:127.0.0.1"), eq(30)))
                .thenReturn(RateLimitResult.allowed(10));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/abc1234");
        request.addHeader("X-Forwarded-For", "203.0.113.5"); // attacker-supplied, must be ignored
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        verify(rateLimitService).checkAndIncrement(eq("ip:127.0.0.1"), eq(30));
        verify(rateLimitService, never()).checkAndIncrement(eq("ip:203.0.113.5"), eq(30));
    }

    @Test
    void authenticatedRequestIsKeyedByJwtSubjectWithAuthenticatedLimit() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(jwtAuthentication("user-42"));
        when(rateLimitService.checkAndIncrement(eq("user:user-42"), eq(60)))
                .thenReturn(RateLimitResult.allowed(59));

        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/urls");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        verify(rateLimitService).checkAndIncrement(eq("user:user-42"), eq(60));
        assertThat(response.getHeader("X-RateLimit-Remaining")).isEqualTo("59");
    }

    @Test
    void rejectedRequestReturns429WithRetryAfterHeaderAndErrorBodyAndDoesNotContinueTheChain() throws Exception {
        when(rateLimitService.checkAndIncrement(eq("ip:127.0.0.1"), eq(30)))
                .thenReturn(RateLimitResult.rejected(60));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/abc1234");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("60");
        assertThat(response.getContentAsString()).contains("RATE_LIMIT_EXCEEDED");
        assertThat(chain.getRequest()).isNull(); // chain never invoked
    }

    @Test
    void actuatorRequestsBypassRateLimitingEntirely() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        verifyNoInteractions(rateLimitService);
        assertThat(chain.getRequest()).isNotNull();
    }

    private JwtAuthenticationToken jwtAuthentication(String subject) {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "HS256")
                .claim("sub", subject)
                .subject(subject)
                .build();
        return new JwtAuthenticationToken(jwt);
    }
}
