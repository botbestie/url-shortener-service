package com.example.shortener.common.exception;

/**
 * Base type for all business/domain exceptions the API surfaces deliberately.
 * {@link com.example.shortener.common.exception.GlobalExceptionHandler} maps
 * these to consistent {@link ErrorResponse} bodies using {@link #getErrorCode()}.
 */
public abstract class ApiException extends RuntimeException {

    private final ErrorCode errorCode;

    protected ApiException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
