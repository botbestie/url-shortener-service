package com.example.shortener.url.controller;

import com.example.shortener.common.config.AppProperties;
import com.example.shortener.ratelimit.RateLimitFilterConfig;
import com.example.shortener.ratelimit.RateLimitResult;
import com.example.shortener.ratelimit.RateLimitService;
import com.example.shortener.security.JwtAuthConverter;
import com.example.shortener.security.RestAccessDeniedHandler;
import com.example.shortener.security.RestAuthenticationEntryPoint;
import com.example.shortener.security.SecurityConfig;
import com.example.shortener.url.service.UrlService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RedirectController.class)
@Import({SecurityConfig.class, JwtAuthConverter.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class, RateLimitFilterConfig.class})
@EnableConfigurationProperties(AppProperties.class)
class RedirectControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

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
    void redirectIsPubliclyAccessibleWithoutAuthentication() throws Exception {
        when(urlService.resolveForRedirect("abc1234")).thenReturn("https://example.com/target");

        mockMvc.perform(get("/abc1234"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://example.com/target"));
    }
}
