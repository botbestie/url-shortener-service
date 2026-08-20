package com.example.shortener.url.service;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * Generates Base62 short codes using SecureRandom - not a predictable
 * sequence/counter, so codes are non-sequential and difficult to predict
 * (raising the cost of guessing/enumeration, not a cryptographic guarantee
 * against it - short codes are identifiers, not authentication secrets; see
 * docs/ai-engineering-log.md for the precise framing). This alone does not
 * guarantee uniqueness (birthday-paradox collisions are possible, however
 * unlikely); see ShortUrlWriter for why the DB unique constraint plus retry
 * is the actual uniqueness guarantee, not this class.
 */
@Component
public class ShortCodeGenerator {

    private static final char[] ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private final SecureRandom secureRandom = new SecureRandom();

    public String generate(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(ALPHABET[secureRandom.nextInt(ALPHABET.length)]);
        }
        return sb.toString();
    }
}
