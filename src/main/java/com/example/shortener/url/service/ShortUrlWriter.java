package com.example.shortener.url.service;

import com.example.shortener.url.entity.ShortUrl;
import com.example.shortener.url.repository.ShortUrlRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Isolated on purpose: each insert attempt runs in its own REQUIRES_NEW
 * transaction so a unique-constraint violation on short_code only rolls
 * back that single attempt, not the caller's transaction. Without this, a
 * failed flush inside a shared transaction would mark it rollback-only,
 * making every subsequent retry attempt fail too. This also has to be a
 * separate bean from UrlService: calling an @Transactional method via
 * `this.insertAttempt(...)` from within the same class bypasses Spring's
 * proxy and the transaction boundary would silently not apply.
 */
@Component
@RequiredArgsConstructor
public class ShortUrlWriter {

    private final ShortUrlRepository repository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ShortUrl insertAttempt(ShortUrl candidate) throws DataIntegrityViolationException {
        return repository.saveAndFlush(candidate);
    }
}
