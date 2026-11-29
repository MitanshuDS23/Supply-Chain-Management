package com.example.common.web;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * Base for business errors that map straight to an HTTP status. Throw one of the subclasses
 * (for example {@link ResourceNotFoundException}); {@link GlobalExceptionHandler} turns it into the JSON error body.
 */
@Getter
public class ApiException extends RuntimeException {

    private final HttpStatus status;

    public ApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }
}
