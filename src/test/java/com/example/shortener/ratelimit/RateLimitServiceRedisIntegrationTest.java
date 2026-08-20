package com.example.shortener.ratelimit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises RateLimitService against a real Redis instead of a mock.
 * A mocked RedisTemplate can't catch serializer bugs: an earlier version of
 * this service used the app's JSON-configured RedisTemplate<String, Object>
 * for the INCR/EXPIRE Lua script, which silently JSON-quoted the ARGV
 * seconds value ("60" instead of 60) and broke the EXPIRE call inside the
 * script on every fresh key - counters never expired. Caught only by
 * checking the key's TTL against a live Redis, which is what this test does.
 */
@Testcontainers
class RateLimitServiceRedisIntegrationTest {

    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    static LettuceConnectionFactory connectionFactory;
    static RateLimitService rateLimitService;
    static StringRedisTemplate redisTemplate;

    @BeforeAll
    static void startRedisAndWireService() {
        REDIS.start();
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getFirstMappedPort());
        connectionFactory.afterPropertiesSet();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
        rateLimitService = new RateLimitService(redisTemplate);
    }

    @AfterAll
    static void stopRedis() {
        connectionFactory.destroy();
        REDIS.stop();
    }

    @Test
    void firstRequestOnAFreshKeyIsAllowedCountsCorrectlyAndSetsExpiry() {
        String key = "test:" + System.nanoTime();

        RateLimitResult result = rateLimitService.checkAndIncrement(key, 5);

        assertThat(result.allowed()).isTrue();
        assertThat(result.remaining()).isEqualTo(4);
        Long ttl = redisTemplate.getExpire("ratelimit:" + key);
        assertThat(ttl).isPositive();
    }

    @Test
    void rejectsOnceTheLimitIsExceededAndReportsRetryAfter() {
        String key = "test:" + System.nanoTime();

        for (int i = 0; i < 3; i++) {
            assertThat(rateLimitService.checkAndIncrement(key, 3).allowed()).isTrue();
        }

        RateLimitResult result = rateLimitService.checkAndIncrement(key, 3);

        assertThat(result.allowed()).isFalse();
        assertThat(result.retryAfterSeconds()).isEqualTo(60);
    }
}
