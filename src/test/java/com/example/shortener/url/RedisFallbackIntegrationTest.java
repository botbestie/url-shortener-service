package com.example.shortener.url;

import com.example.shortener.AbstractIntegrationTest;
import com.example.shortener.security.JwtIssuer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Proves the "Redis is a cache, not the source of truth" requirement:
 * Redis is pointed at a port nothing is listening on, so every cache
 * operation fails, yet create + redirect must still work end-to-end via
 * Postgres alone.
 */
@SpringBootTest
@AutoConfigureMockMvc
class RedisFallbackIntegrationTest extends AbstractIntegrationTest {

    @DynamicPropertySource
    static void unreachableRedis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> "localhost");
        registry.add("spring.data.redis.port", () -> 1); // nothing listens here
        registry.add("spring.data.redis.timeout", () -> "300ms");
        registry.add("spring.data.redis.connect-timeout", () -> "300ms");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtIssuer jwtIssuer;

    @Test
    void createAndRedirectStillWorkWhenRedisIsUnreachable() throws Exception {
        String authHeader = "Bearer " + jwtIssuer.issue("owner-2", List.of("USER"));

        String createBody = objectMapper.writeValueAsString(Map.of("url", "https://www.example.com/fallback"));
        String createResponse = mockMvc.perform(post("/api/v1/urls")
                        .header("Authorization", authHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        String shortCode = objectMapper.readTree(createResponse).get("shortCode").asText();

        mockMvc.perform(get("/" + shortCode))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://www.example.com/fallback"));
    }
}
