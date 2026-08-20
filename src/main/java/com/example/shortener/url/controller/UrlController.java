package com.example.shortener.url.controller;

import com.example.shortener.url.dto.AnalyticsResponse;
import com.example.shortener.url.dto.CreateUrlRequest;
import com.example.shortener.url.dto.UrlDetailsResponse;
import com.example.shortener.url.dto.UrlResponse;
import com.example.shortener.url.service.UrlService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/urls")
@RequiredArgsConstructor
public class UrlController {

    private static final String ADMIN_ROLE = "ADMIN";

    // Matches every short code this service can ever produce: generated codes are pure
    // Base62 (see ShortCodeGenerator), custom aliases add '_'/'-' and run 3-20 chars (see
    // CreateUrlRequest); 20 also matches the short_code column width. Rejects obvious junk
    // (path traversal, oversized strings) before it reaches the database at all.
    private static final String SHORT_CODE_PATTERN = "^[A-Za-z0-9_-]{1,20}$";

    private final UrlService urlService;

    /**
     * Validates the destination URL (http/https only, must have a hostname), reserves a
     * short code (random, or the given customAlias), and returns it. The caller (from the
     * JWT {@code sub} claim) becomes the owner.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UrlResponse create(@Valid @RequestBody CreateUrlRequest request, @AuthenticationPrincipal Jwt jwt) {
        return urlService.createShortUrl(request, jwt.getSubject());
    }

    /**
     * Available to any authenticated user, not just the owner. Deliberately excludes click
     * count / last-accessed-at - that's owner/admin-only data, see /analytics.
     */
    @GetMapping("/{shortCode}")
    public UrlDetailsResponse getDetails(
            @PathVariable @Pattern(regexp = SHORT_CODE_PATTERN, message = "must be a valid short code") String shortCode) {
        return urlService.getUrlDetails(shortCode);
    }

    /**
     * Soft-delete: sets active=false and evicts the Redis cache entry. Owner or admin only;
     * the redirect endpoint then treats this short code as not-found.
     */
    @DeleteMapping("/{shortCode}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable @Pattern(regexp = SHORT_CODE_PATTERN, message = "must be a valid short code") String shortCode,
            @AuthenticationPrincipal Jwt jwt) {
        urlService.deactivateUrl(shortCode, jwt.getSubject(), isAdmin(jwt));
    }

    /**
     * Total clicks and last-accessed timestamp, updated asynchronously off the redirect
     * path. Owner or admin only.
     */
    @GetMapping("/{shortCode}/analytics")
    public AnalyticsResponse analytics(
            @PathVariable @Pattern(regexp = SHORT_CODE_PATTERN, message = "must be a valid short code") String shortCode,
            @AuthenticationPrincipal Jwt jwt) {
        return urlService.getAnalytics(shortCode, jwt.getSubject(), isAdmin(jwt));
    }

    private boolean isAdmin(Jwt jwt) {
        List<String> roles = jwt.getClaimAsStringList("roles");
        return roles != null && roles.contains(ADMIN_ROLE);
    }
}
