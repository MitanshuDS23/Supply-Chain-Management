package com.example.gateway.filter;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class TokenBucketRateLimiterTest {

    private final AtomicLong now = new AtomicLong(1_000_000_000L);
    private final TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(20, Duration.ofMinutes(1), 100, now::get);

    @Test
    void allowsCapacityThenDeniesWithRetryAfter() {
        for (int i = 0; i < 20; i++) {
            assertThat(limiter.tryAcquire("1.2.3.4").allowed()).as("request %d", i + 1).isTrue();
        }
        TokenBucketRateLimiter.Decision denied = limiter.tryAcquire("1.2.3.4");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.remaining()).isZero();
        assertThat(denied.retryAfterSeconds()).isEqualTo(3); // 60s / 20 tokens
    }

    @Test
    void refillsContinuously() {
        for (int i = 0; i < 20; i++) {
            limiter.tryAcquire("ip");
        }
        assertThat(limiter.tryAcquire("ip").allowed()).isFalse();
        now.addAndGet(Duration.ofSeconds(3).toNanos());
        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();
        assertThat(limiter.tryAcquire("ip").allowed()).isFalse();
    }

    @Test
    void clientsAreIndependent() {
        for (int i = 0; i < 20; i++) {
            limiter.tryAcquire("a");
        }
        assertThat(limiter.tryAcquire("a").allowed()).isFalse();
        assertThat(limiter.tryAcquire("b").allowed()).isTrue();
    }

    @Test
    void idleBucketsAreEvicted() {
        limiter.tryAcquire("a");
        limiter.tryAcquire("b");
        assertThat(limiter.trackedKeys()).isEqualTo(2);
        now.addAndGet(Duration.ofMinutes(2).toNanos());
        limiter.tryAcquire("c");
        assertThat(limiter.trackedKeys()).isEqualTo(1);
    }

    @Test
    void overCapacitySweepsAreThrottledAndOnlyDropIdleClients() {
        TokenBucketRateLimiter small = new TokenBucketRateLimiter(20, Duration.ofMinutes(1), 2, now::get);
        small.tryAcquire("a");
        small.tryAcquire("b");
        small.tryAcquire("c"); // over maxKeys, but the last sweep was < 1s ago and nobody is idle
        assertThat(small.trackedKeys()).isEqualTo(3);
        now.addAndGet(Duration.ofSeconds(61).toNanos());
        small.tryAcquire("d");
        assertThat(small.trackedKeys()).isEqualTo(1);
    }
}
