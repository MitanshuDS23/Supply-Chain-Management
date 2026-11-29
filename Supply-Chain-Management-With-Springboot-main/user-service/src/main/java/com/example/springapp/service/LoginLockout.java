package com.example.springapp.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Login lockout per account: after {@code security.login.max-failures} failed logins in a row the account is
 * locked for {@code security.login.lockout-duration}. While it is locked, a login answers 429 and the password is
 * not checked. A successful login (or a password change) sets the counter back to 0; until then every further
 * failed attempt after the lock has ended locks the account again. {@code max-failures=0} switches the lockout off.
 *
 * <p>This class only holds the settings and the time calculations. The counter and the end of the lock are
 * columns of the users row; they are changed only by the UPDATE queries in {@code UsersRepo}, which count an
 * attempt BEFORE its password is checked ({@code UsersRepo.reserveLoginAttempt}).
 */
@Component
public class LoginLockout {

    private final int maxFailures;
    private final Duration duration;
    private final Clock clock;

    /** {@code lockout-duration} can be written as "PT5M" (ISO-8601) or simply as "5m". */
    @Autowired
    public LoginLockout(@Value("${security.login.max-failures:5}") int maxFailures,
            @Value("${security.login.lockout-duration:PT5M}") String duration) {
        this(maxFailures, DurationStyle.detectAndParse(duration.trim()), Clock.systemUTC());
    }

    /** The clock is a parameter so that tests can set the time. */
    public LoginLockout(int maxFailures, Duration duration, Clock clock) {
        boolean lockoutEnabled = maxFailures > 0;
        boolean durationInvalid = duration == null || duration.isNegative() || duration.isZero();
        if (lockoutEnabled && durationInvalid) {
            throw new IllegalArgumentException("security.login.lockout-duration must be positive");
        }
        this.maxFailures = Math.max(maxFailures, 0);
        this.duration = duration;
        this.clock = clock;
    }

    public boolean enabled() {
        return maxFailures > 0;
    }

    public int maxFailures() {
        return maxFailures;
    }

    public Instant now() {
        return clock.instant();
    }

    /** When a lock that starts at {@code now} ends. */
    public Instant lockEnd(Instant now) {
        return now.plus(duration);
    }

    /** Whether a lock that ends at {@code lockedUntil} (null = no lock) is still running at {@code now}. */
    public boolean lockedAt(Instant lockedUntil, Instant now) {
        return enabled() && lockedUntil != null && lockedUntil.isAfter(now);
    }

    /** Seconds from {@code now} until the lock ends, rounded up and at least 1. Used for the Retry-After header. */
    public long retryAfterSeconds(Instant lockedUntil, Instant now) {
        long millis = Duration.between(now, lockedUntil).toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }
}
