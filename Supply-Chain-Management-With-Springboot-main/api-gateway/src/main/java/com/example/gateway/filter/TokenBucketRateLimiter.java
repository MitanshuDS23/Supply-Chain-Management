package com.example.gateway.filter;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Simple in-memory token bucket per key (client IP + path): {@code capacity} requests per
 * {@code period}, refilled continuously (no burst at window boundaries). Idle buckets are evicted
 * periodically and whenever more than {@code maxKeys} clients are tracked. Single-instance only:
 * with several gateway replicas each enforces its own limit.
 */
public class TokenBucketRateLimiter {

    public record Decision(boolean allowed, int limit, long remaining, long retryAfterSeconds) {
    }

    private static final class Bucket {
        double tokens;
        long lastRefillNanos;

        Bucket(double tokens, long now) {
            this.tokens = tokens;
            this.lastRefillNanos = now;
        }
    }

    private static final long MIN_SWEEP_INTERVAL_NANOS = 1_000_000_000L;

    private final int capacity;
    private final double tokensPerNano;
    private final long fullRefillNanos;
    private final int maxKeys;
    private final LongSupplier nanoClock;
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
        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(capacity, now));
        synchronized (bucket) {
            long elapsed = Math.max(0, now - bucket.lastRefillNanos);
            bucket.tokens = Math.min(capacity, bucket.tokens + elapsed * tokensPerNano);
            bucket.lastRefillNanos = now;
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return new Decision(true, capacity, (long) Math.floor(bucket.tokens), 0);
            }
            long waitNanos = (long) Math.ceil((1.0 - bucket.tokens) / tokensPerNano);
            long retryAfter = Math.max(1, (waitNanos + 999_999_999L) / 1_000_000_000L);
            return new Decision(false, capacity, 0, retryAfter);
        }
    }

    int trackedKeys() {
        return buckets.size();
    }

    /**
     * Drops buckets that have been idle long enough to be full again (they carry no state). Runs
     * once per period, or at most once per second while more than {@code maxKeys} clients are tracked.
     */
    private void sweepIfNeeded(long now) {
        long last = lastSweep.get();
        long sinceLast = now - last;
        boolean due = sinceLast >= fullRefillNanos || (buckets.size() > maxKeys && sinceLast >= MIN_SWEEP_INTERVAL_NANOS);
        if (!due || !lastSweep.compareAndSet(last, now)) {
            return;
        }
        buckets.entrySet().removeIf(e -> {
            Bucket b = e.getValue();
            synchronized (b) {
                return now - b.lastRefillNanos >= fullRefillNanos;
            }
        });
    }
}
