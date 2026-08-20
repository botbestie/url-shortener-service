package com.example.shortener.url.controller;

import com.example.shortener.url.service.UrlService;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

/**
 * Public redirect endpoint, kept deliberately separate from UrlController
 * (which lives under /api/v1/urls and requires auth) so the security
 * allowlist can permit exactly this one root-level path without touching
 * the authenticated API surface.
 */
@RestController
@RequiredArgsConstructor
public class RedirectController {

    // Same shape as UrlController's SHORT_CODE_PATTERN. Validating this here matters more
    // than anywhere else in the app: this is the one public, unauthenticated endpoint, so
    // rejecting junk input before it reaches Redis/Postgres is real hardening, not just tidiness.
    private static final String SHORT_CODE_PATTERN = "^[A-Za-z0-9_-]{1,20}$";

    private final UrlService urlService;

    /**
     * Public, no authentication required. Looks up the short code (Redis first, falling
     * back to Postgres), confirms it's active and not expired, then redirects.
     */
    @GetMapping("/{shortCode}")
    public ResponseEntity<Void> redirect(
            @PathVariable @Pattern(regexp = SHORT_CODE_PATTERN, message = "must be a valid short code") String shortCode) {
        String originalUrl = urlService.resolveForRedirect(shortCode);
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(originalUrl))
                .build();
    }
}
