package com.example.shortener.url.dto;

import java.time.Instant;

/**
 * Deliberately excludes clickCount/lastAccessedAt: the spec restricts the
 * analytics endpoint to owner/admin, while this endpoint is "any
 * authenticated user". Including click stats here would leak
 * analytics-owner-only data through a wider-access endpoint.
 *
 * <p>Also deliberately excludes ownerId for the same reason: this endpoint is
 * reachable by any authenticated user (not just the owner/admin), and the
 * owner's identity (the JWT subject of whoever created the link) is not
 * needed by any caller of this endpoint - exposing it would let any
 * authenticated user learn who created an arbitrary short link just by
 * knowing its code. Owner-scoped data belongs behind an owner/admin-gated
 * endpoint (see /analytics), not this general-access one.
 */
public record UrlDetailsResponse(
        String shortCode,
        String shortUrl,
        String originalUrl,
        boolean active,
        Instant createdAt,
        Instant expiresAt
) {
}
