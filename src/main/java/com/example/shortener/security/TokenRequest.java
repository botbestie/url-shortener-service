package com.example.shortener.security;

import jakarta.validation.constraints.NotBlank;

public record TokenRequest(
        @NotBlank(message = "must not be blank") String subject,
        boolean admin
) {
}
