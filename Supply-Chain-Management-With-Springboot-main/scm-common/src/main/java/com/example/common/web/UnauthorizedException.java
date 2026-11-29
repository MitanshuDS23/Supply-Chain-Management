package com.example.common.web;

import org.springframework.http.HttpStatus;

/** 401: bad credentials, disabled account or no authenticated caller. */
public class UnauthorizedException extends ApiException {
    public UnauthorizedException(String message) {
        super(HttpStatus.UNAUTHORIZED, message);
    }
}
