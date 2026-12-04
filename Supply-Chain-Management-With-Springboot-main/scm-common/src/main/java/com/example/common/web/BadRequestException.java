package com.example.common.web;

import org.springframework.http.HttpStatus;

/** 400: the request is not valid (a wrong or missing value, or a rule broken by the input). */
public class BadRequestException extends ApiException {
    public BadRequestException(String message) {
        super(HttpStatus.BAD_REQUEST, message);
    }
}
