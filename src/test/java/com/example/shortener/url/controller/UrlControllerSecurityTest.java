package com.example.shortener.url.controller;

import com.example.shortener.common.config.AppProperties;
import com.example.shortener.common.exception.ForbiddenException;
import com.example.shortener.ratelimit.RateLimitFilterConfig;
import com.example.shortener.ratelimit.RateLimitResult;
import com.example.shortener.ratelimit.RateLimitService;
import com.example.shortener.security.JwtAuthConverter;
import com.example.shortener.security.RestAccessDeniedHandler;
import com.example.shortener.security.RestAuthenticationEntryPoint;
import com.example.shortener.security.SecurityConfig;
import com.example.shortener.url.dto.UrlResponse;
import com.example.shortener.url.service.UrlService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Exercises the real SecurityConfig filter chain against UrlController,
 * using SecurityMockMvcRequestPostProcessors.jwt() to stand in for a
 * decoded token rather than a real JwtDecoder (see the @MockBean JwtDecoder
 * below - its only job is to satisfy bean wiring for the resource server
 * configurer; it is never actually invoked by these tests).
 */
@WebMvcTest(UrlController.class)
@Import({SecurityConfig.class, JwtAuthConverter.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class, RateLimitFilterConfig.class})
@EnableConfigurationProperties(AppProperties.class)
class UrlControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private UrlService urlService;

    @MockBean
    private JwtDecoder jwtDecoder;

    @MockBean
    private RateLimitService rateLimitService;

    @BeforeEach
    void allowAllRequestsThroughRateLimiter() {
        when(rateLimitService.checkAndIncrement(any(), anyInt())).thenReturn(RateLimitResult.allowed(1000));
    }

    @Test
    void postWithoutJwtReturns401() throws Exception {
        mockMvc.perform(post("/api/v1/urls")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUrlBody("https://example.com", null, null))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void authenticatedPostCreatesUrl() throws Exception {
        UrlResponse response = new UrlResponse("abc1234", "http://localhost:8080/abc1234", "https://example.com", Instant.now(), null);
        when(urlService.createShortUrl(any(), eq("user-1"))).thenReturn(response);

        mockMvc.perform(post("/api/v1/urls")
                        .with(jwt().jwt(j -> j.subject("user-1")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new CreateUrlBody("https://example.com", null, null))))
                .andExpect(status().isCreated());
    }

    @Test
    void nonOwnerCannotDeleteAnotherUsersUrl() throws Exception {
        doThrow(new ForbiddenException("not your url"))
                .when(urlService).deactivateUrl(eq("abc1234"), eq("intruder"), eq(false));

        mockMvc.perform(delete("/api/v1/urls/abc1234").with(jwt().jwt(j -> j.subject("intruder"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void analyticsWithoutJwtReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/urls/abc1234/analytics"))
                .andExpect(status().isUnauthorized());
    }

    private record CreateUrlBody(String url, String customAlias, Instant expiresAt) {
    }
}
