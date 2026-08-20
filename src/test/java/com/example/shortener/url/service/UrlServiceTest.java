package com.example.shortener.url.service;

import com.example.shortener.analytics.ClickRecordedEvent;
import com.example.shortener.common.config.AppProperties;
import com.example.shortener.common.exception.AliasAlreadyExistsException;
import com.example.shortener.common.exception.ForbiddenException;
import com.example.shortener.common.exception.InvalidUrlException;
import com.example.shortener.common.exception.ShortCodeGenerationException;
import com.example.shortener.common.exception.UrlExpiredException;
import com.example.shortener.common.exception.UrlNotFoundException;
import com.example.shortener.common.validation.UrlValidationService;
import com.example.shortener.url.dto.CreateUrlRequest;
import com.example.shortener.url.dto.UrlResponse;
import com.example.shortener.url.entity.ShortUrl;
import com.example.shortener.url.repository.ShortUrlRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UrlServiceTest {

    @Mock
    private ShortUrlRepository repository;
    @Mock
    private ShortUrlWriter writer;
    @Mock
    private ShortCodeGenerator codeGenerator;
    @Mock
    private UrlValidationService urlValidationService;
    @Mock
    private UrlCacheService cacheService;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private UrlService urlService;

    @BeforeEach
    void setUp() {
        AppProperties appProperties = new AppProperties(
                "https://short.example",
                new AppProperties.ShortCode(7, 3),
                new AppProperties.Jwt("url-shortener-service", 60, "test-secret-value-not-used-in-this-test"),
                new AppProperties.Cors(java.util.List.of("http://localhost:3000")),
                new AppProperties.Cache(3_600_000),
                new AppProperties.RateLimit(60, 30));
        urlService = new UrlService(repository, writer, codeGenerator, urlValidationService, cacheService, eventPublisher, appProperties);
    }

    @Test
    void createsShortUrlWithGeneratedCode() {
        CreateUrlRequest request = new CreateUrlRequest("https://example.com/page", null, null);
        when(codeGenerator.generate(7)).thenReturn("abc1234");
        ShortUrl persisted = shortUrl("abc1234", "https://example.com/page", "user-1");
        when(writer.insertAttempt(any())).thenReturn(persisted);

        UrlResponse response = urlService.createShortUrl(request, "user-1");

        assertThat(response.shortCode()).isEqualTo("abc1234");
        assertThat(response.shortUrl()).isEqualTo("https://short.example/abc1234");
        assertThat(response.originalUrl()).isEqualTo("https://example.com/page");
        verify(urlValidationService).validate("https://example.com/page");
    }

    @Test
    void propagatesInvalidUrlFromValidationService() {
        CreateUrlRequest request = new CreateUrlRequest("javascript:alert(1)", null, null);
        doThrow(new InvalidUrlException("bad scheme")).when(urlValidationService).validate("javascript:alert(1)");

        assertThatThrownBy(() -> urlService.createShortUrl(request, "user-1"))
                .isInstanceOf(InvalidUrlException.class);
        verify(writer, never()).insertAttempt(any());
    }

    @Test
    void duplicateCustomAliasFailsWithoutRetrying() {
        CreateUrlRequest request = new CreateUrlRequest("https://example.com", "taken", null);
        when(writer.insertAttempt(any())).thenThrow(new DataIntegrityViolationException("unique violation"));

        assertThatThrownBy(() -> urlService.createShortUrl(request, "user-1"))
                .isInstanceOf(AliasAlreadyExistsException.class);
        // A user-chosen alias colliding is a real conflict - must not silently retry with a different code.
        verify(writer, times(1)).insertAttempt(any());
    }

    @Test
    void generatedCodeCollisionIsRetriedUntilSuccess() {
        CreateUrlRequest request = new CreateUrlRequest("https://example.com", null, null);
        when(codeGenerator.generate(7)).thenReturn("aaaaaaa", "bbbbbbb", "ccccccc");
        ShortUrl persisted = shortUrl("ccccccc", "https://example.com", "user-1");
        when(writer.insertAttempt(any()))
                .thenThrow(new DataIntegrityViolationException("collision"))
                .thenThrow(new DataIntegrityViolationException("collision"))
                .thenReturn(persisted);

        UrlResponse response = urlService.createShortUrl(request, "user-1");

        assertThat(response.shortCode()).isEqualTo("ccccccc");
        verify(writer, times(3)).insertAttempt(any());
    }

    @Test
    void exhaustingRetryAttemptsThrows() {
        CreateUrlRequest request = new CreateUrlRequest("https://example.com", null, null);
        when(codeGenerator.generate(7)).thenReturn("aaaaaaa", "bbbbbbb", "ccccccc");
        when(writer.insertAttempt(any())).thenThrow(new DataIntegrityViolationException("collision"));

        assertThatThrownBy(() -> urlService.createShortUrl(request, "user-1"))
                .isInstanceOf(ShortCodeGenerationException.class);
        verify(writer, times(3)).insertAttempt(any());
    }

    @Test
    void resolveForRedirectServesFromCacheOnHit() {
        when(cacheService.get("abc1234")).thenReturn(Optional.of(new CachedUrl("https://example.com/cached", true, null)));

        String url = urlService.resolveForRedirect("abc1234");

        assertThat(url).isEqualTo("https://example.com/cached");
        verify(repository, never()).findByShortCode(any());
        verify(eventPublisher).publishEvent(any(ClickRecordedEvent.class));
    }

    @Test
    void resolveForRedirectFallsBackToDatabaseOnCacheMiss() {
        when(cacheService.get("abc1234")).thenReturn(Optional.empty());
        ShortUrl entity = shortUrl("abc1234", "https://example.com/from-db", "user-1");
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.of(entity));

        String url = urlService.resolveForRedirect("abc1234");

        assertThat(url).isEqualTo("https://example.com/from-db");
        verify(cacheService).put(eq("abc1234"), any(CachedUrl.class));
    }

    @Test
    void resolveForRedirectThrowsNotFoundWhenMissing() {
        when(cacheService.get("missing")).thenReturn(Optional.empty());
        when(repository.findByShortCode("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> urlService.resolveForRedirect("missing"))
                .isInstanceOf(UrlNotFoundException.class);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    void resolveForRedirectTreatsInactiveAsNotFound() {
        when(cacheService.get("inactive")).thenReturn(Optional.empty());
        ShortUrl entity = shortUrl("inactive", "https://example.com", "user-1");
        entity.setActive(false);
        when(repository.findByShortCode("inactive")).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> urlService.resolveForRedirect("inactive"))
                .isInstanceOf(UrlNotFoundException.class);
    }

    @Test
    void resolveForRedirectThrowsExpiredForPastExpiry() {
        when(cacheService.get("expired")).thenReturn(Optional.empty());
        ShortUrl entity = shortUrl("expired", "https://example.com", "user-1");
        entity.setExpiresAt(Instant.now().minus(1, ChronoUnit.DAYS));
        when(repository.findByShortCode("expired")).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> urlService.resolveForRedirect("expired"))
                .isInstanceOf(UrlExpiredException.class);
    }

    @Test
    void ownerCanDeactivateTheirOwnUrl() {
        ShortUrl entity = shortUrl("abc1234", "https://example.com", "owner-1");
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.of(entity));

        urlService.deactivateUrl("abc1234", "owner-1", false);

        assertThat(entity.isActive()).isFalse();
        verify(cacheService).evict("abc1234");
    }

    @Test
    void nonOwnerCannotDeactivateAnotherUsersUrl() {
        ShortUrl entity = shortUrl("abc1234", "https://example.com", "owner-1");
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> urlService.deactivateUrl("abc1234", "someone-else", false))
                .isInstanceOf(ForbiddenException.class);
        assertThat(entity.isActive()).isTrue();
    }

    @Test
    void adminCanDeactivateAnyUsersUrl() {
        ShortUrl entity = shortUrl("abc1234", "https://example.com", "owner-1");
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.of(entity));

        urlService.deactivateUrl("abc1234", "admin-1", true);

        assertThat(entity.isActive()).isFalse();
    }

    @Test
    void nonOwnerCannotViewAnalytics() {
        ShortUrl entity = shortUrl("abc1234", "https://example.com", "owner-1");
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> urlService.getAnalytics("abc1234", "someone-else", false))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void ownerCanViewTheirOwnAnalytics() {
        ShortUrl entity = shortUrl("abc1234", "https://example.com", "owner-1");
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.of(entity));

        var analytics = urlService.getAnalytics("abc1234", "owner-1", false);

        assertThat(analytics.shortCode()).isEqualTo("abc1234");
        assertThat(analytics.totalClicks()).isEqualTo(entity.getClickCount());
    }

    @Test
    void adminCanViewAnyUsersAnalytics() {
        ShortUrl entity = shortUrl("abc1234", "https://example.com", "owner-1");
        when(repository.findByShortCode("abc1234")).thenReturn(Optional.of(entity));

        var analytics = urlService.getAnalytics("abc1234", "admin-1", true);

        assertThat(analytics.shortCode()).isEqualTo("abc1234");
    }

    @Test
    void createsShortUrlWithCustomAlias() {
        CreateUrlRequest request = new CreateUrlRequest("https://example.com/page", "my-alias", null);
        ShortUrl persisted = shortUrl("my-alias", "https://example.com/page", "user-1");
        when(writer.insertAttempt(any())).thenReturn(persisted);

        UrlResponse response = urlService.createShortUrl(request, "user-1");

        assertThat(response.shortCode()).isEqualTo("my-alias");
        verify(codeGenerator, never()).generate(anyInt());
        verify(writer, times(1)).insertAttempt(any());
    }

    private ShortUrl shortUrl(String shortCode, String originalUrl, String ownerId) {
        return ShortUrl.builder()
                .shortCode(shortCode)
                .originalUrl(originalUrl)
                .ownerId(ownerId)
                .createdAt(Instant.now())
                .build();
    }
}
