package com.example.shortener.common.validation;

import com.example.shortener.common.config.AppProperties;
import com.example.shortener.common.exception.InvalidUrlException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UrlValidationServiceTest {

    private final UrlValidationService validationService = new UrlValidationService(
            new AppProperties(
                    "https://short.example",
                    new AppProperties.ShortCode(7, 3),
                    new AppProperties.Jwt("url-shortener-service", 60, "test-secret-value-not-used-in-this-test"),
                    new AppProperties.Cors(List.of("http://localhost:3000")),
                    new AppProperties.Cache(3_600_000),
                    new AppProperties.RateLimit(60, 30)));

    @ParameterizedTest
    @ValueSource(strings = {
            "https://www.example.com/products/123",
            "http://example.com",
            "https://example.com:8443/path?query=1"
    })
    void acceptsValidHttpAndHttpsUrls(String url) {
        assertThatCode(() -> validationService.validate(url)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "javascript:alert(1)",
            "file:///etc/passwd",
            "ftp://example.com/file",
            "data:text/html,<script>alert(1)</script>",
            "mailto:someone@example.com"
    })
    void rejectsDisallowedSchemes(String url) {
        assertThatThrownBy(() -> validationService.validate(url))
                .isInstanceOf(InvalidUrlException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https:///no-host", "https://", "https:///"})
    void rejectsUrlsMissingHost(String url) {
        assertThatThrownBy(() -> validationService.validate(url))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsBlankUrl() {
        assertThatThrownBy(() -> validationService.validate("  "))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsUrlExceedingMaxLength() {
        String longUrl = "https://example.com/" + "a".repeat(2048);
        assertThatThrownBy(() -> validationService.validate(longUrl))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsUserInfoInUrl() {
        assertThatThrownBy(() -> validationService.validate("https://trusted.com@evil.com/phish"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsSyntacticallyInvalidUrl() {
        assertThatThrownBy(() -> validationService.validate("ht!tp://%%%broken"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsUrlPointingBackAtThisServicesOwnHost() {
        assertThatThrownBy(() -> validationService.validate("https://short.example/abc1234"))
                .isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsUrlPointingBackAtThisServicesOwnHostRegardlessOfCase() {
        assertThatThrownBy(() -> validationService.validate("https://SHORT.EXAMPLE/abc1234"))
                .isInstanceOf(InvalidUrlException.class);
    }
}
