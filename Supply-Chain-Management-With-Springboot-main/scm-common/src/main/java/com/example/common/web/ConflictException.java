package com.example.common.web;

import org.springframework.http.HttpStatus;

/** 409: the request does not fit the current data (for example a duplicate, or a record in the wrong state). */
public class ConflictException extends ApiException {
    public ConflictException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}
