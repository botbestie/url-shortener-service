package com.example.shortener.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class RateLimitServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    private RateLimitService rateLimitService;

    @BeforeEach
    void setUp() {
        rateLimitService = new RateLimitService(redisTemplate);
    }

    @Test
    void allowsRequestUnderTheLimitAndReportsRemaining() {
        doReturn(5L).when(redisTemplate).execute(any(RedisScript.class), anyList(), any());

        RateLimitResult result = rateLimitService.checkAndIncrement("user:owner-1", 10);

        assertThat(result.allowed()).isTrue();
        assertThat(result.remaining()).isEqualTo(5);
    }

    @Test
    void rejectsRequestOnceCountExceedsTheLimit() {
        doReturn(11L).when(redisTemplate).execute(any(RedisScript.class), anyList(), any());

        RateLimitResult result = rateLimitService.checkAndIncrement("user:owner-1", 10);

        assertThat(result.allowed()).isFalse();
        assertThat(result.retryAfterSeconds()).isEqualTo(60);
    }

    @Test
    void failsOpenWhenRedisThrows() {
        doThrow(new RuntimeException("connection refused")).when(redisTemplate).execute(any(RedisScript.class), anyList(), any());

        RateLimitResult result = rateLimitService.checkAndIncrement("ip:127.0.0.1", 10);

        assertThat(result.allowed()).isTrue();
    }
}
