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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.greaterThan;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end lifecycle against real Postgres and real Redis containers,
 * driven through the actual security filter chain with a genuine signed
 * JWT (not a mocked principal) - this is the closest thing in the suite
 * to "does the whole app actually work".
 */
@SpringBootTest
@AutoConfigureMockMvc
class UrlLifecycleIntegrationTest extends AbstractIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtIssuer jwtIssuer;

    @Test
    void fullCreateRedirectAnalyticsDeleteLifecycle() throws Exception {
        String token = jwtIssuer.issue("owner-1", List.of("USER"));
        String authHeader = "Bearer " + token;

        String createBody = objectMapper.writeValueAsString(Map.of("url", "https://www.example.com/products/123"));
        String createResponse = mockMvc.perform(post("/api/v1/urls")
                        .header("Authorization", authHeader)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shortCode").exists())
                .andReturn().getResponse().getContentAsString();

        String shortCode = objectMapper.readTree(createResponse).get("shortCode").asText();

        // Before any redirect, analytics must report zero clicks - not null, not absent.
        mockMvc.perform(get("/api/v1/urls/" + shortCode + "/analytics").header("Authorization", authHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalClicks").value(0));

        // Redirect twice - first hits Postgres and populates the cache, second is a cache hit.
        mockMvc.perform(get("/" + shortCode))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://www.example.com/products/123"));
        mockMvc.perform(get("/" + shortCode))
                .andExpect(status().isFound());

        // Click analytics are processed asynchronously; poll briefly for the count to land.
        awaitClickCountAtLeast(shortCode, authHeader, 1);

        // Details are visible to any authenticated user (not just the owner), but deliberately
        // exclude both click stats (see /analytics) and ownerId (see UrlDetailsResponse javadoc).
        mockMvc.perform(get("/api/v1/urls/" + shortCode).header("Authorization", authHeader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shortCode").value(shortCode))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.ownerId").doesNotExist());

        mockMvc.perform(delete("/api/v1/urls/" + shortCode).header("Authorization", authHeader))
                .andExpect(status().isNoContent());

        // A deactivated URL is treated as not-found on redirect.
        mockMvc.perform(get("/" + shortCode))
                .andExpect(status().isNotFound());
    }

    private void awaitClickCountAtLeast(String shortCode, String authHeader, int minimum) throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            String body = mockMvc.perform(get("/api/v1/urls/" + shortCode + "/analytics").header("Authorization", authHeader))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            if (objectMapper.readTree(body).get("totalClicks").asLong() >= minimum) {
                return;
            }
            Thread.sleep(100);
        }
        mockMvc.perform(get("/api/v1/urls/" + shortCode + "/analytics").header("Authorization", authHeader))
                .andExpect(jsonPath("$.totalClicks", greaterThan(0)));
    }
}
