package com.example.shortener.url.service;

import com.example.shortener.analytics.ClickRecordedEvent;
import com.example.shortener.common.config.AppProperties;
import com.example.shortener.common.exception.AliasAlreadyExistsException;
import com.example.shortener.common.exception.ForbiddenException;
import com.example.shortener.common.exception.ShortCodeGenerationException;
import com.example.shortener.common.exception.UrlExpiredException;
import com.example.shortener.common.exception.UrlNotFoundException;
import com.example.shortener.common.validation.UrlValidationService;
import com.example.shortener.url.dto.AnalyticsResponse;
import com.example.shortener.url.dto.CreateUrlRequest;
import com.example.shortener.url.dto.UrlDetailsResponse;
import com.example.shortener.url.dto.UrlResponse;
import com.example.shortener.url.entity.ShortUrl;
import com.example.shortener.url.repository.ShortUrlRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class UrlService {

    private static final Logger log = LoggerFactory.getLogger(UrlService.class);

    // GET /{shortCode} is a public, single-path-segment wildcard, so a
    // user-chosen alias could in principle shadow a real route. None of our
    // actual routes are single-segment today, but denylisting cheaply closes
    // the gap for good rather than relying on that happening to remain true.
    private static final Set<String> RESERVED_ALIASES =
            Set.of("api", "actuator", "swagger-ui", "v3", "favicon.ico", "auth", "error");

    private final ShortUrlRepository repository;
    private final ShortUrlWriter writer;
    private final ShortCodeGenerator codeGenerator;
    private final UrlValidationService urlValidationService;
    private final UrlCacheService cacheService;
    private final ApplicationEventPublisher eventPublisher;
    private final AppProperties appProperties;

    public UrlResponse createShortUrl(CreateUrlRequest request, String ownerId) {
        urlValidationService.validate(request.url());

        ShortUrl saved = (request.customAlias() != null && !request.customAlias().isBlank())
                ? insertWithCustomAlias(request, ownerId)
                : insertWithGeneratedCode(request, ownerId);

        return toUrlResponse(saved);
    }

    private ShortUrl insertWithCustomAlias(CreateUrlRequest request, String ownerId) {
        String alias = request.customAlias();
        if (RESERVED_ALIASES.contains(alias.toLowerCase())) {
            throw new AliasAlreadyExistsException(alias);
        }
        ShortUrl candidate = buildCandidate(request, ownerId, alias);
        try {
            return writer.insertAttempt(candidate);
        } catch (DataIntegrityViolationException e) {
            // A caller-chosen alias colliding is a real conflict, not a transient
            // generation collision - fail immediately rather than silently
            // substituting a different code than what was requested.
            throw new AliasAlreadyExistsException(request.customAlias());
        }
    }

    private ShortUrl insertWithGeneratedCode(CreateUrlRequest request, String ownerId) {
        int maxAttempts = appProperties.shortcode().maxGenerationAttempts();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            String code = codeGenerator.generate(appProperties.shortcode().length());
            ShortUrl candidate = buildCandidate(request, ownerId, code);
            try {
                return writer.insertAttempt(candidate);
            } catch (DataIntegrityViolationException e) {
                log.warn("Short code collision on attempt {}/{} (code={})", attempt, maxAttempts, code);
            }
        }
        throw new ShortCodeGenerationException(maxAttempts);
    }

    private ShortUrl buildCandidate(CreateUrlRequest request, String ownerId, String shortCode) {
        return ShortUrl.builder()
                .shortCode(shortCode)
                .originalUrl(request.url())
                .ownerId(ownerId)
                .expiresAt(request.expiresAt())
                .build();
    }

    /**
     * Cache-aside redirect resolution: Redis first, Postgres on miss (or on
     * any Redis failure), populate Redis after a DB read. Click analytics are
     * published after the redirect target is resolved, via
     * ApplicationEventPublisher.publishEvent, which hands off to the
     * @Async-annotated ClickEventListener. Under normal executor capacity the
     * listener runs asynchronously and this method returns without waiting
     * for it. If AsyncConfig's analyticsExecutor is saturated, its
     * CallerRunsPolicy runs the listener synchronously on this method's own
     * thread instead - in that case this method's return IS delayed by the
     * click-recording work. See docs/architecture.md's "Analytics" section
     * for the full semantics; do not describe this as never blocking.
     */
    public String resolveForRedirect(String shortCode) {
        CachedUrl cached = cacheService.get(shortCode).orElse(null);

        String originalUrl;
        if (cached != null) {
            assertServable(shortCode, cached.active(), cached.isExpired());
            originalUrl = cached.originalUrl();
        } else {
            ShortUrl entity = repository.findByShortCode(shortCode)
                    .orElseThrow(() -> new UrlNotFoundException(shortCode));
            assertServable(shortCode, entity.isActive(), entity.isExpired());
            cacheService.put(shortCode, CachedUrl.from(entity));
            originalUrl = entity.getOriginalUrl();
        }

        eventPublisher.publishEvent(new ClickRecordedEvent(shortCode, Instant.now()));
        return originalUrl;
    }

    private void assertServable(String shortCode, boolean active, boolean expired) {
        if (!active) {
            // Deactivated URLs are treated as not-found rather than a distinct
            // status, so callers can't distinguish "never existed" from
            // "deleted" - avoids leaking the existence of a deactivated link.
            throw new UrlNotFoundException(shortCode);
        }
        if (expired) {
            throw new UrlExpiredException(shortCode);
        }
    }

    public UrlDetailsResponse getUrlDetails(String shortCode) {
        ShortUrl entity = repository.findByShortCode(shortCode)
                .orElseThrow(() -> new UrlNotFoundException(shortCode));
        return new UrlDetailsResponse(
                entity.getShortCode(),
                buildShortUrl(entity.getShortCode()),
                entity.getOriginalUrl(),
                entity.isActive(),
                entity.getCreatedAt(),
                entity.getExpiresAt());
    }

    public void deactivateUrl(String shortCode, String callerId, boolean isAdmin) {
        ShortUrl entity = repository.findByShortCode(shortCode)
                .orElseThrow(() -> new UrlNotFoundException(shortCode));
        requireOwnerOrAdmin(entity, callerId, isAdmin);

        entity.setActive(false);
        repository.save(entity);
        cacheService.evict(shortCode);
    }

    public AnalyticsResponse getAnalytics(String shortCode, String callerId, boolean isAdmin) {
        ShortUrl entity = repository.findByShortCode(shortCode)
                .orElseThrow(() -> new UrlNotFoundException(shortCode));
        requireOwnerOrAdmin(entity, callerId, isAdmin);

        return new AnalyticsResponse(entity.getShortCode(), entity.getClickCount(), entity.getLastAccessedAt());
    }

    /**
     * Deliberately app-defined logic (not @PreAuthorize) so it's a plain,
     * Mockito-testable method: ownership can only be known by loading the
     * resource, so this can't be expressed as a request-level security
     * annotation without an extra lookup anyway.
     */
    private void requireOwnerOrAdmin(ShortUrl entity, String callerId, boolean isAdmin) {
        if (!isAdmin && !entity.getOwnerId().equals(callerId)) {
            throw new ForbiddenException("You do not have access to this resource");
        }
    }

    private UrlResponse toUrlResponse(ShortUrl entity) {
        return new UrlResponse(
                entity.getShortCode(),
                buildShortUrl(entity.getShortCode()),
                entity.getOriginalUrl(),
                entity.getCreatedAt(),
                entity.getExpiresAt());
    }

    private String buildShortUrl(String shortCode) {
        return appProperties.baseUrl() + "/" + shortCode;
    }
}
