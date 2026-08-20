package com.example.shortener.common.exception;

public class UrlNotFoundException extends ApiException {

    public UrlNotFoundException(String shortCode) {
        super(ErrorCode.URL_NOT_FOUND, "No URL found for short code '" + shortCode + "'");
    }
}
