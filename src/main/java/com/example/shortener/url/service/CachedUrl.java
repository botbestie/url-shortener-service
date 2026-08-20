package com.example.shortener.url.service;

import java.time.Instant;

/**
 * What we actually cache in Redis for a shortCode. The spec frames this as
 * "shortCode -> originalUrl", but caching only the raw string would force
 * every redirect - hit or miss - back to Postgres anyway just to check
 * active/expiry, defeating the point of caching the hot redirect path.
 * Caching this small projection lets a cache HIT serve a redirect decision
 * entirely without touching the database.
 */
public record CachedUrl(String originalUrl, boolean active, Instant expiresAt) {

    public static CachedUrl from(com.example.shortener.url.entity.ShortUrl entity) {
        return new CachedUrl(entity.getOriginalUrl(), entity.isActive(), entity.getExpiresAt());
    }

    public boolean isExpired() {
        return expiresAt != null && expiresAt.isBefore(Instant.now());
    }
}
