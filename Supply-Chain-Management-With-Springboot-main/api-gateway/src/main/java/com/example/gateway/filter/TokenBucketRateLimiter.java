package com.example.gateway.filter;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * In-memory rate limiter: each key (client IP + path) has a bucket of "capacity" tokens; a request takes one and
 * is refused when no whole token is left. Tokens come back evenly over "period". Each gateway counts on its own.
 */
public class TokenBucketRateLimiter {

    public record Decision(boolean allowed, int limit, long remaining, long retryAfterSeconds) {
    }

    /** Used only inside synchronized (bucket). */
    private static final class Bucket {
        double tokens;
        long lastRefillNanos;

        Bucket(double tokens, long now) {
            this.tokens = tokens;
            this.lastRefillNanos = now;
        }
    }

    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    private static final long MIN_SWEEP_INTERVAL_NANOS = 1_000_000_000L;

    private final int capacity;
    private final double tokensPerNano;
    private final long fullRefillNanos;
    private final int maxKeys;
    /** Passed in so that tests can move time forward. */
    private final LongSupplier nanoClock;
    /** Concurrent: many requests use it at the same moment. */
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong lastSweep;

    public TokenBucketRateLimiter(int capacity, Duration period, int maxKeys, LongSupplier nanoClock) {
        if (capacity < 1 || period.isZero() || period.isNegative()) {
            throw new IllegalArgumentException("capacity must be >= 1 and period > 0");
        }
        this.capacity = capacity;
        this.fullRefillNanos = period.toNanos();
        this.tokensPerNano = (double) capacity / fullRefillNanos;
        this.maxKeys = Math.max(maxKeys, 1);
        this.nanoClock = nanoClock;
        this.lastSweep = new AtomicLong(nanoClock.getAsLong());
    }

    public Decision tryAcquire(String key) {
        long now = nanoClock.getAsLong();
        sweepIfNeeded(now);
        // A key without a bucket gets a full one.
        Bucket bucket = buckets.computeIfAbsent(key, newKey -> new Bucket(capacity, now));
        // Requests with the same key may come together: one at a time changes the bucket.
        synchronized (bucket) {
            refill(bucket, now);
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                long tokensLeft = (long) Math.floor(bucket.tokens);
                return new Decision(true, capacity, tokensLeft, 0);
            }
            return new Decision(false, capacity, 0, secondsUntilNextToken(bucket));
        }
    }

    private void refill(Bucket bucket, long now) {
        long elapsedNanos = Math.max(0, now - bucket.lastRefillNanos);
        bucket.tokens = Math.min(capacity, bucket.tokens + elapsedNanos * tokensPerNano);
        bucket.lastRefillNanos = now;
    }

    private long secondsUntilNextToken(Bucket bucket) {
        long waitNanos = (long) Math.ceil((1.0 - bucket.tokens) / tokensPerNano);
        long waitSeconds = (waitNanos + (NANOS_PER_SECOND - 1)) / NANOS_PER_SECOND; // round up
        return Math.max(1, waitSeconds);
    }

    /** Used by the tests. */
    int trackedKeys() {
        return buckets.size();
    }

    /**
     * Removes buckets unused for a whole period (they would be full again anyway): once per period, or up to once
     * a second while more than maxKeys keys are remembered.
     */
    private void sweepIfNeeded(long now) {
        long lastSweepNanos = lastSweep.get();
        long nanosSinceLastSweep = now - lastSweepNanos;

        boolean periodPassed = nanosSinceLastSweep >= fullRefillNanos;
        boolean tooManyKeys = buckets.size() > maxKeys;
        boolean oneSecondPassed = nanosSinceLastSweep >= MIN_SWEEP_INTERVAL_NANOS;
        boolean sweepIsDue = periodPassed || (tooManyKeys && oneSecondPassed);
        if (!sweepIsDue) {
            return;
        }
        // Several requests can get here at the same moment: compareAndSet lets only one of them do the clean-up.
        boolean thisThreadSweeps = lastSweep.compareAndSet(lastSweepNanos, now);
        if (!thisThreadSweeps) {
            return;
        }
        buckets.entrySet().removeIf(entry -> isIdle(entry.getValue(), now));
    }

    private boolean isIdle(Bucket bucket, long now) {
        synchronized (bucket) {
            return now - bucket.lastRefillNanos >= fullRefillNanos;
        }
    }
}
