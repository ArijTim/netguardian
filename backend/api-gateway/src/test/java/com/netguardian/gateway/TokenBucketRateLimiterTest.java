package com.netguardian.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TokenBucketRateLimiterTest {

    private final AtomicLong now = new AtomicLong(0);
    private final TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(60, now::get); // 1 token / s

    @Test
    void allowsBurstUpToCapacityThenRefuses() {
        for (int i = 0; i < 60; i++) assertThat(limiter.tryAcquire("ip")).isTrue();
        assertThat(limiter.tryAcquire("ip")).isFalse();
    }

    @Test
    void refillsContinuously() {
        for (int i = 0; i < 60; i++) limiter.tryAcquire("ip");
        now.addAndGet(1_000_000_000L); // +1 s → one token back
        assertThat(limiter.tryAcquire("ip")).isTrue();
        assertThat(limiter.tryAcquire("ip")).isFalse();
    }

    @Test
    void keysAreIndependent() {
        for (int i = 0; i < 60; i++) limiter.tryAcquire("a");
        assertThat(limiter.tryAcquire("a")).isFalse();
        assertThat(limiter.tryAcquire("b")).isTrue();
    }
}
