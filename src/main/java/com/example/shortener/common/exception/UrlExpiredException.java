package com.example.shortener.common.exception;

public class UrlExpiredException extends ApiException {

    public UrlExpiredException(String shortCode) {
        super(ErrorCode.URL_EXPIRED, "URL for short code '" + shortCode + "' has expired");
    }
}
