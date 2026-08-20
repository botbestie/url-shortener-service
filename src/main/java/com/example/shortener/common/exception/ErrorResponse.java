package com.example.shortener.common.exception;

import java.time.Instant;

/**
 * Consistent error body for every non-2xx response. `traceId` correlates
 * a client-visible failure with server-side structured logs without ever
 * exposing a stack trace.
 */
public record ErrorResponse(
        String code,
        String message,
        Instant timestamp,
        String traceId,
        String path
) {

    public static ErrorResponse of(ErrorCode code, String message, String traceId, String path) {
        return new ErrorResponse(code.name(), message, Instant.now(), traceId, path);
    }
}
