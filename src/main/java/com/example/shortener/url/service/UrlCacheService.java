package com.example.shortener.url.service;

import com.example.shortener.common.config.AppProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Explicit cache-aside gateway to Redis for shortCode -> CachedUrl lookups.
 * Redis is never the source of truth: every method here swallows and logs
 * infrastructure failures (connection refused, timeout, serialization
 * error) rather than propagating them, so a Redis outage degrades the
 * service to "every redirect hits Postgres" instead of taking it down.
 */
@Component
@RequiredArgsConstructor
public class UrlCacheService {

    private static final Logger log = LoggerFactory.getLogger(UrlCacheService.class);
    private static final String KEY_PREFIX = "shorturl:";

    private final RedisTemplate<String, Object> redisTemplate;
    private final AppProperties appProperties;

    public Optional<CachedUrl> get(String shortCode) {
        try {
            Object value = redisTemplate.opsForValue().get(key(shortCode));
            if (value instanceof CachedUrl cachedUrl) {
                return Optional.of(cachedUrl);
            }
            return Optional.empty();
        } catch (Exception e) {
            log.warn("Redis GET failed for shortCode={}, falling back to database: {}", shortCode, e.getMessage());
            return Optional.empty();
        }
    }

    public void put(String shortCode, CachedUrl cachedUrl) {
        try {
            redisTemplate.opsForValue().set(key(shortCode), cachedUrl, Duration.ofMillis(appProperties.cache().ttlMillis()));
        } catch (Exception e) {
            log.warn("Redis SET failed for shortCode={}, continuing without cache: {}", shortCode, e.getMessage());
        }
    }

    public void evict(String shortCode) {
        try {
            redisTemplate.delete(key(shortCode));
        } catch (Exception e) {
            log.warn("Redis DELETE failed for shortCode={}: {}", shortCode, e.getMessage());
        }
    }

    private String key(String shortCode) {
        return KEY_PREFIX + shortCode;
    }
}
