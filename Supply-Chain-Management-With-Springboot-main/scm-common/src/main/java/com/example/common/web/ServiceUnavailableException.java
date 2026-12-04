package com.example.common.web;

import org.springframework.http.HttpStatus;

/** 503: another service that this one needs is unavailable or did not answer as expected. */
public class ServiceUnavailableException extends ApiException {
    public ServiceUnavailableException(String message) {
        super(HttpStatus.SERVICE_UNAVAILABLE, message);
    }
}
