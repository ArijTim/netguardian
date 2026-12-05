package com.netguardian.gateway;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * In-memory token bucket per key (client IP). Good enough for a single gateway instance; a horizontally
 * scaled gateway would move this to Redis (RequestRateLimiter). Refill is continuous: capacity per minute.
 */
public class TokenBucketRateLimiter {

    private record Bucket(double tokens, long lastRefillNanos) {
    }

    private static final int MAX_KEYS = 50_000;
    private final double capacity;
    private final double refillPerNano;
    private final LongSupplier clock;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public TokenBucketRateLimiter(int perMinute, LongSupplier nanoClock) {
        this.capacity = Math.max(1, perMinute);
        this.refillPerNano = this.capacity / 60_000_000_000d;
        this.clock = nanoClock;
    }

    public TokenBucketRateLimiter(int perMinute) {
        this(perMinute, System::nanoTime);
    }

    /** @return true when the call is allowed (one token consumed). */
    public boolean tryAcquire(String key) {
        if (buckets.size() > MAX_KEYS) buckets.clear(); // crude memory bound under address spraying
        long now = clock.getAsLong();
        boolean[] allowed = {false};
        buckets.compute(key, (k, b) -> {
            double tokens = b == null ? capacity : Math.min(capacity, b.tokens() + (now - b.lastRefillNanos()) * refillPerNano);
            if (tokens >= 1) {
                allowed[0] = true;
                tokens -= 1;
            }
            return new Bucket(tokens, now);
        });
        return allowed[0];
    }

    /** Seconds until the next token is available for a key that was just refused. */
    public long retryAfterSeconds() {
        return Math.max(1, (long) Math.ceil(1 / (refillPerNano * 1_000_000_000d)));
    }
}
