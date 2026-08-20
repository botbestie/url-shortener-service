package com.example.shortener.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Type-safe binding for the "app.*" tree in application.yml. Bound via
 * constructor binding (implicit for records) and discovered through
 * @ConfigurationPropertiesScan on ShortenerApplication.
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String baseUrl,
        ShortCode shortcode,
        Jwt jwt,
        Cors cors,
        Cache cache,
        RateLimit rateLimit
) {

    public record ShortCode(int length, int maxGenerationAttempts) {
    }

    public record Jwt(String issuer, long expirationMinutes, String secret) {
    }

    public record Cors(List<String> allowedOrigins) {
    }

    public record Cache(long ttlMillis) {
    }

    public record RateLimit(int authenticatedPerMinute, int anonymousPerMinute) {
    }
}
