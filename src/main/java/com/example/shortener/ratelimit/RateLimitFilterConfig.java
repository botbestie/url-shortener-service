package com.example.shortener.ratelimit;

import com.example.shortener.common.config.AppProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Builds RateLimitFilter as a plain @Bean (not @Component) so SecurityConfig
 * is the only place that registers it, at the specific point in the filter
 * chain it needs to run - see RateLimitFilter's Javadoc.
 */
@Configuration
public class RateLimitFilterConfig {

    @Bean
    public RateLimitFilter rateLimitFilter(RateLimitService rateLimitService, AppProperties appProperties, ObjectMapper objectMapper) {
        return new RateLimitFilter(rateLimitService, appProperties, objectMapper);
    }
}
