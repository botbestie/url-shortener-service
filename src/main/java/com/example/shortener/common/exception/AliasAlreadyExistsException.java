package com.example.shortener.common.exception;

public class AliasAlreadyExistsException extends ApiException {

    public AliasAlreadyExistsException(String alias) {
        super(ErrorCode.ALIAS_ALREADY_EXISTS, "Custom alias '" + alias + "' is already in use");
    }
}
