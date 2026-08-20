package com.example.shortener.url.dto;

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
 */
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
