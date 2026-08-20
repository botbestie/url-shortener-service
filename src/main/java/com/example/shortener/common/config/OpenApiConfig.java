package com.example.shortener.common.config;

import com.example.shortener.security.AuthController;
import com.example.shortener.url.controller.RedirectController;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;

import java.util.ArrayList;
import java.util.Set;

/**
 * springdoc-openapi auto-discovers every @RestController on the classpath
 * (UrlController, RedirectController, AuthController) with no controller-level
 * OpenAPI annotations needed on any of them - this bean only supplies document
 * metadata and the global JWT bearer security scheme springdoc can't infer on
 * its own, so Swagger UI shows an "Authorize" button.
 */
@Configuration
public class OpenApiConfig {

    private static final String BEARER_AUTH_SCHEME = "bearerAuth";

    // The two handler methods SecurityConfig actually permits without authentication
    // (POST /api/v1/auth/token, GET /{shortCode}). Kept here rather than as controller
    // annotations so this stays a documentation-only concern with a single source of
    // truth to maintain (this set) in sync with SecurityConfig's allowlist - not a
    // second, annotation-based copy of the authorization rules scattered across controllers.
    private static final Set<Class<?>> PUBLIC_CONTROLLERS = Set.of(AuthController.class, RedirectController.class);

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

    /**
     * Applied to every discovered operation by springdoc. The global security item on
     * the OpenAPI bean above makes every operation require bearerAuth by default; this
     * clears that requirement specifically for AuthController and RedirectController's
     * handler methods, the only two SecurityConfig actually permits without a JWT. An
     * empty (not null) security list on an Operation is meaningful in the OpenAPI spec -
     * it explicitly overrides the document-level default to "no auth required" for that
     * operation, rather than inheriting it.
     */
    @Bean
    public OperationCustomizer publicEndpointSecurityCustomizer() {
        return (Operation operation, HandlerMethod handlerMethod) -> {
            if (PUBLIC_CONTROLLERS.contains(handlerMethod.getBeanType())) {
                operation.setSecurity(new ArrayList<>());
            }
            return operation;
        };
    }
}
