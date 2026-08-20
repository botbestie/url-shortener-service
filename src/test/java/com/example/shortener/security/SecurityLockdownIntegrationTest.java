package com.example.shortener.security;

import com.example.shortener.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.utility.DockerImageName;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Proves two SecurityConfig claims that no other test exercises end to end:
 * actuator is locked down to ROLE_ADMIN (with only "health" actually exposed,
 * per application.yml), and anyRequest().denyAll() really does reject a
 * request that doesn't match any explicit allowlist entry - as opposed to
 * merely requiring authentication, which a permissive default would also
 * satisfy. Uses a real Redis container (like UrlLifecycleIntegrationTest) so
 * the health assertion reflects an actually-healthy system, not an
 * incidentally-broken one - see RedisFallbackIntegrationTest for the
 * dedicated "Redis is down" scenario, which is orthogonal to what's tested here.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SecurityLockdownIntegrationTest extends AbstractIntegrationTest {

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
    private JwtIssuer jwtIssuer;

    @Test
    void actuatorHealthIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
    }

    @Test
    void nonHealthActuatorRequiresAuthentication() throws Exception {
        mockMvc.perform(get("/actuator/env"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void nonHealthActuatorRejectsNonAdminUser() throws Exception {
        String token = jwtIssuer.issue("user-1", List.of("USER"));
        mockMvc.perform(get("/actuator/env").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void nonHealthActuatorPassesSecurityForAdminButOnlyHealthIsActuallyExposed() throws Exception {
        // management.endpoints.web.exposure.include is "health" only, so an ADMIN clears the
        // ROLE_ADMIN authorization check but the endpoint itself isn't registered - 404, not 403.
        String token = jwtIssuer.issue("admin-1", List.of("ADMIN"));
        mockMvc.perform(get("/actuator/env").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void unlistedRouteAndMethodCombinationIsDeniedNotJustUnauthenticated() throws Exception {
        // PUT on /api/v1/urls/{shortCode} matches no explicit rule in SecurityConfig
        // (only GET/DELETE are allowlisted there) - anyRequest().denyAll() must reject it
        // even for an authenticated caller, proving the default isn't merely "authenticated()".
        String token = jwtIssuer.issue("user-1", List.of("USER"));
        mockMvc.perform(put("/api/v1/urls/abc1234").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }
}
