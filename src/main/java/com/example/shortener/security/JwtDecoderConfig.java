package com.example.shortener.security;

import com.example.shortener.common.config.AppProperties;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

/**
 * Spring Boot only auto-configures a JwtDecoder from jwk-set-uri,
 * issuer-uri, or public-key-location - there is no autoconfiguration path
 * for a symmetric (HMAC) secret, which is what this self-issuing resource
 * server needs. Built by hand here, using the same secret as JwtIssuer.
 *
 * <p>{@code NimbusJwtDecoder.withSecretKey(...).build()} only wires up
 * {@link JwtTimestampValidator} by default (expiry/not-before) - unlike the
 * {@code issuer-uri} autoconfiguration path, it does NOT validate the
 * {@code iss} claim, so that's added explicitly here. With a single shared
 * HMAC secret the signature itself is still the primary trust anchor (only a
 * holder of the secret can produce a valid signature), but validating issuer
 * is cheap, standard defense-in-depth, and closes the gap between what this
 * decoder does and what the issuer-uri autoconfiguration path would have
 * done for free.
 */
@Configuration
@RequiredArgsConstructor
public class JwtDecoderConfig {

    private static final Logger log = LoggerFactory.getLogger(JwtDecoderConfig.class);

    // Must match application.yml's app.jwt.secret default exactly - used only to detect
    // and loudly warn if a deployment is still running with the shipped placeholder.
    private static final String LOCAL_DEV_DEFAULT_SECRET = "local-dev-only-secret-key-please-override-in-real-envs";
    private static final int MIN_HS256_SECRET_BYTES = 32; // HS256 minimum key length per RFC 7518

    private final AppProperties appProperties;

    @Bean
    public JwtDecoder jwtDecoder() {
        String secret = appProperties.jwt().secret();
        byte[] secretBytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < MIN_HS256_SECRET_BYTES) {
            // Fail fast at startup rather than letting every request fail signature
            // verification with a confusing runtime error once traffic arrives.
            throw new IllegalStateException(
                    "app.jwt.secret must be at least " + MIN_HS256_SECRET_BYTES + " bytes (HS256 minimum key length)");
        }
        if (LOCAL_DEV_DEFAULT_SECRET.equals(secret)) {
            // Not a hard failure: this default must keep the app runnable out of the box
            // for local development and this assessment's demo flow. A loud warning is the
            // practical middle ground - see docs/risks-and-tradeoffs.md.
            log.warn("app.jwt.secret is still the shipped local-dev default value - "
                    + "this MUST be overridden via JWT_SECRET outside local development");
        }

        SecretKeySpec key = new SecretKeySpec(secretBytes, "HmacSHA256");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();

        OAuth2TokenValidator<Jwt> withIssuer = new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(),
                new JwtIssuerValidator(appProperties.jwt().issuer()));
        decoder.setJwtValidator(withIssuer);

        return decoder;
    }
}
