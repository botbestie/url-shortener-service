package com.example.shortener.url.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/**
 * `url` is checked here only for "present and reasonably sized"; the actual
 * scheme/host validation is delegated to UrlValidationService so that logic
 * has exactly one home. `customAlias` and `expiresAt` are optional - see
 * README "Assumptions" for why both are nullable.
 *
 * <p>The type-level @Schema(example=...) below is documentation only - it
 * changes what Swagger UI pre-fills in "Try it out" (springdoc otherwise
 * defaults every String field to the literal placeholder "string", which
 * fails UrlValidationService's scheme check) - it does not add a runtime
 * constraint or change the wire contract. A whole-object example is used
 * (rather than per-field @Schema(example=...) on each record component)
 * because springdoc-openapi 2.6.0 / swagger-core 2.2.22 do not reliably
 * resolve per-component @Schema examples on Java records - verified
 * directly against /v3/api-docs: per-field annotations compiled correctly
 * onto the field/accessor/constructor-parameter (confirmed via reflection)
 * but were not reflected in the generated schema, while this type-level
 * form is.
 */
@Schema(example = """
        {
          "url": "https://www.example.com/products/123",
          "customAlias": "my-custom-alias",
          "expiresAt": "2026-12-31T23:59:59Z"
        }""")
public record CreateUrlRequest(

        @NotBlank(message = "must not be blank")
        @Size(max = 2048, message = "must be at most 2048 characters")
        String url,

        @Pattern(regexp = "^[A-Za-z0-9_-]{3,20}$", message = "must be 3-20 characters of letters, digits, '_' or '-'")
        String customAlias,

        @Future(message = "must be in the future")
        Instant expiresAt
) {
}
