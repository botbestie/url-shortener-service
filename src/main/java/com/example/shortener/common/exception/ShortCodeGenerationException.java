package com.example.shortener.common.exception;

/**
 * Raised when all retry attempts at generating a unique short code are
 * exhausted (see ShortUrlWriter). This is an operational anomaly - either
 * the keyspace is under real pressure or something is wrong with the
 * generator/DB - not a client input problem, hence INTERNAL_ERROR.
 */
public class ShortCodeGenerationException extends ApiException {

    public ShortCodeGenerationException(int attempts) {
        super(ErrorCode.INTERNAL_ERROR, "Failed to generate a unique short code after " + attempts + " attempts");
    }
}
