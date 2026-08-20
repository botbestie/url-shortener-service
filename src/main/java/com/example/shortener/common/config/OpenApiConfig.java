package com.example.shortener.common.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * springdoc-openapi auto-discovers every @RestController on the classpath
 * (UrlController, RedirectController, AuthController) with no annotations
 * needed on any of them - this bean only supplies document metadata and the
 * global JWT bearer security scheme springdoc can't infer on its own, so
 * Swagger UI shows an "Authorize" button. Applying the scheme globally
 * (rather than per-operation) means every operation is shown as requiring
 * it in the UI, including the two that don't (POST /api/v1/auth/token,
 * GET /{shortCode}) - a minor cosmetic inaccuracy accepted here specifically
 * to avoid adding per-controller annotations for a documentation-only concern.
 */
@Configuration
public class OpenApiConfig {

    private static final String BEARER_AUTH_SCHEME = "bearerAuth";

    @Bean
    public OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("URL Shortener API")
                        .description("Production-style URL shortening service built as an AI-assisted engineering assessment")
                        .version("1.0.0"))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH_SCHEME, new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")));
    }
}
