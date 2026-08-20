package com.example.shortener.ratelimit;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Fixed-window counter (INCR + conditional EXPIRE, atomic via a single Lua
 * script so concurrent requests for the same key can't race between the two
 * commands). Uses StringRedisTemplate rather than the app's JSON-configured
 * RedisTemplate<String, Object> (see RedisConfig): that template's
 * GenericJackson2JsonRedisSerializer would JSON-quote the ARGV seconds value
 * before it reaches the script (e.g. "60" instead of 60), which breaks the
 * EXPIRE call inside Lua on every fresh key. Both templates share the same
 * underlying RedisConnectionFactory, so this still inherits the "Redis is
 * never the source of truth" contract as UrlCacheService: any Redis failure
 * fails open (request allowed) instead of taking the service down.
 */
@Component
@RequiredArgsConstructor
public class RateLimitService {

    private static final Logger log = LoggerFactory.getLogger(RateLimitService.class);
    private static final String KEY_PREFIX = "ratelimit:";
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private static final DefaultRedisScript<Long> INCREMENT_SCRIPT = new DefaultRedisScript<>(
            "local current = redis.call('INCR', KEYS[1])\n"
                    + "if current == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end\n"
                    + "return current",
            Long.class);

    private final StringRedisTemplate redisTemplate;

    public RateLimitResult checkAndIncrement(String key, int limitPerMinute) {
        try {
            Long count = redisTemplate.execute(INCREMENT_SCRIPT, List.of(KEY_PREFIX + key), String.valueOf(WINDOW.toSeconds()));
            if (count == null) {
                return RateLimitResult.allowed(limitPerMinute);
            }
            if (count <= limitPerMinute) {
                return RateLimitResult.allowed(limitPerMinute - count);
            }
            return RateLimitResult.rejected(WINDOW.toSeconds());
        } catch (Exception e) {
            log.warn("Redis rate-limit check failed for key={}, failing open: {}", key, e.getMessage());
            return RateLimitResult.allowed(limitPerMinute);
        }
    }
}
