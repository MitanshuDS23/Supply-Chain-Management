package com.example.springapp.service;

import com.example.common.web.ApiException;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/** 429: login to an account that is locked after too many failed attempts. */
@Getter
public class LoginLockedException extends ApiException {

    public static final String MESSAGE = "Too many failed login attempts; try again later";

    /** Seconds until the lock ends (at least 1), sent as the Retry-After header. */
    private final long retryAfterSeconds;

    public LoginLockedException(long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, MESSAGE);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }
}
