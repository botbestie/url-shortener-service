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

import static org.hamcrest.Matchers.empty;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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

    @Test
    void swaggerUiIsPubliclyAccessibleWithoutAuthentication() throws Exception {
        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk());
    }

    @Test
    void apiDocsIsPubliclyAccessibleAndListsAllExistingEndpoints() throws Exception {
        // Proves auto-discovery (no @Operation/@Tag annotations anywhere in the controllers)
        // actually picked up every existing endpoint, not just that the JSON is reachable.
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/urls'].post").exists())
                .andExpect(jsonPath("$.paths['/api/v1/urls/{shortCode}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/v1/urls/{shortCode}'].delete").exists())
                .andExpect(jsonPath("$.paths['/api/v1/urls/{shortCode}/analytics'].get").exists())
                .andExpect(jsonPath("$.paths['/{shortCode}'].get").exists())
                .andExpect(jsonPath("$.paths['/api/v1/auth/token'].post").exists());
    }

    @Test
    void addingSwaggerDidNotWeakenExistingEndpointProtection() throws Exception {
        // Same assertion UrlControllerSecurityTest already makes at the @WebMvcTest slice level;
        // repeated here against the full security chain (real JwtDecoder, real filter order)
        // specifically to prove the new permitAll rules didn't accidentally widen anything else.
        mockMvc.perform(post("/api/v1/urls"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void openApiSecurityMetadataMatchesSecurityConfigsActualAllowlist() throws Exception {
        // OpenApiConfig's OpenAPI bean applies bearerAuth as the document-level default
        // security requirement, which every operation inherits unless it explicitly
        // overrides it. The OperationCustomizer bean sets an explicit empty security list
        // (security: []) on AuthController/RedirectController's two public handlers only,
        // which per the OpenAPI spec overrides the inherited default to "no auth required"
        // for just those two - proven here directly against the generated spec.
        //
        // POST /api/v1/urls deliberately has no per-operation "security" key at all (not an
        // empty one) - springdoc doesn't materialize the inherited default onto every
        // operation, it just omits the field and lets OpenAPI's inheritance rule apply, so
        // "still protected" is proven by confirming (a) no override is present here and
        // (b) the document-level default it inherits is in fact bearerAuth.
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/auth/token'].post.security", empty()))
                .andExpect(jsonPath("$.paths['/{shortCode}'].get.security", empty()))
                .andExpect(jsonPath("$.paths['/api/v1/urls'].post.security").doesNotExist())
                .andExpect(jsonPath("$.security[0].bearerAuth").exists());
    }
}
