package com.example.shortener.common.exception;

public class InvalidUrlException extends ApiException {

    public InvalidUrlException(String message) {
        super(ErrorCode.INVALID_URL, message);
    }
}
