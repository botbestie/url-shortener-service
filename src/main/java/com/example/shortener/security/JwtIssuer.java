package com.example.shortener.security;

import com.example.shortener.common.config.AppProperties;
import io.jsonwebtoken.Jwts;
import org.springframework.stereotype.Component;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;

/**
 * Signs demo access tokens with the same HMAC secret the resource server
 * uses to validate them (see JwtDecoderConfig). This service is its own
 * token issuer only because the assessment has no external IdP - see
 * AuthController and README "Assumptions" for why.
 *
 * <p>Both signing here and verification in JwtDecoderConfig pin the
 * algorithm explicitly to HS256 with a plain SecretKeySpec, rather than
 * using jjwt's Keys.hmacShaKeyFor(...) (which silently upgrades to
 * HS384/HS512 based on key byte length) - a length-dependent algorithm
 * choice on one side and a hardcoded expectation on the other is exactly
 * the kind of mismatch that fails signature verification for every token.
 */
@Component
public class JwtIssuer {

    private final SecretKeySpec signingKey;
    private final AppProperties appProperties;

    public JwtIssuer(AppProperties appProperties) {
        this.signingKey = new SecretKeySpec(
                appProperties.jwt().secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.appProperties = appProperties;
    }

    public String issue(String subject, List<String> roles) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(subject)
                .issuer(appProperties.jwt().issuer())
                .claim("roles", roles)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(appProperties.jwt().expirationMinutes(), ChronoUnit.MINUTES)))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }
}
