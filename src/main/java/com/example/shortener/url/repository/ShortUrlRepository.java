package com.example.shortener.url.repository;

import com.example.shortener.url.entity.ShortUrl;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface ShortUrlRepository extends JpaRepository<ShortUrl, UUID> {

    Optional<ShortUrl> findByShortCode(String shortCode);

    /**
     * Atomically increments click_count and bumps last_accessed_at in a single
     * UPDATE, rather than load-mutate-save via the entity. This avoids
     * optimistic-lock (@Version) conflicts between concurrent redirects for the
     * same short code, and keeps the write on the fast, lock-free path since
     * it's invoked from the async analytics listener, not the redirect itself.
     */
    @Modifying
    @Query("UPDATE ShortUrl s SET s.clickCount = s.clickCount + 1, s.lastAccessedAt = :accessedAt " +
            "WHERE s.shortCode = :shortCode")
    int recordClick(@Param("shortCode") String shortCode, @Param("accessedAt") Instant accessedAt);
}
