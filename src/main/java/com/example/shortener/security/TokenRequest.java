package com.example.shortener.security;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

// Whole-object example, not per-field @Schema(example=...) - see CreateUrlRequest's javadoc
// for why per-component examples on records aren't reliably picked up by springdoc 2.6.0.
@Schema(example = """
        {
          "subject": "alice",
          "admin": false
        }""")
public record TokenRequest(
        @NotBlank(message = "must not be blank") String subject,
        boolean admin
) {
}
