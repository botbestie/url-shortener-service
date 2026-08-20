package com.example.shortener.common.validation;

import com.example.shortener.common.config.AppProperties;
import com.example.shortener.common.exception.InvalidUrlException;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;

/**
 * Dedicated, standalone component for validating destination URLs supplied
 * to the shortener. Deliberately isolated from UrlService so it can be unit
 * tested exhaustively without touching the database, and reused anywhere
 * else a URL needs vetting.
 *
 * <p>Uses {@link URI} rather than {@link java.net.URL} to parse: URI parsing
 * is purely syntactic, whereas constructing a URL can trigger a protocol
 * handler lookup. We never want to touch the network while validating input.
 */
@Component
public class UrlValidationService {

    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");
    private static final int MAX_URL_LENGTH = 2048;

    private final String ownHost;

    public UrlValidationService(AppProperties appProperties) {
        this.ownHost = URI.create(appProperties.baseUrl()).getHost();
    }

    /**
     * Validates a candidate destination URL, throwing {@link InvalidUrlException}
     * with a client-safe message if it is not acceptable.
     */
    public void validate(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new InvalidUrlException("URL must not be blank");
        }
        if (rawUrl.length() > MAX_URL_LENGTH) {
            throw new InvalidUrlException("URL exceeds maximum length of " + MAX_URL_LENGTH + " characters");
        }

        URI uri;
        try {
            uri = new URI(rawUrl);
        } catch (URISyntaxException e) {
            throw new InvalidUrlException("URL is not syntactically valid");
        }

        String scheme = uri.getScheme();
        if (scheme == null || !ALLOWED_SCHEMES.contains(scheme.toLowerCase())) {
            throw new InvalidUrlException("URL scheme must be http or https");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new InvalidUrlException("URL must include a valid hostname");
        }

        if (uri.getUserInfo() != null) {
            // Rejects userinfo-in-URL tricks such as https://trusted.com@evil.com,
            // a classic phishing/URL-confusion vector. Not strictly required by
            // "http/https + hostname present", but cheap and worth doing here.
            throw new InvalidUrlException("URL must not contain userinfo credentials");
        }

        if (ownHost != null && ownHost.equalsIgnoreCase(host)) {
            // A short URL that points back at this service's own host would create a
            // redirect loop (or a loop through another short code) the moment it's
            // visited - a correctness/availability bug, not just a security nicety.
            throw new InvalidUrlException("URL must not point back to this service");
        }
    }
}
