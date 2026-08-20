package com.example.shortener.common.exception;

/**
 * Raised by service-layer ownership checks (e.g. delete/analytics on a URL
 * owned by someone else). Deliberately app-defined rather than reusing
 * Spring Security's AccessDeniedException, so authorization logic can be
 * unit tested without any Spring Security machinery on the classpath of the test.
 */
public class ForbiddenException extends ApiException {

    public ForbiddenException(String message) {
        super(ErrorCode.FORBIDDEN, message);
    }
}
