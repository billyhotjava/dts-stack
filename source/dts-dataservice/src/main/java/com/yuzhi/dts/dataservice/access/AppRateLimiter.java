package com.yuzhi.dts.dataservice.access;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;
import org.springframework.stereotype.Component;

/**
 * ADR-11: optional per-app "calls per second" cap. Unset means no limit. In-memory token bucket,
 * valid for the single dataservice instance of V1 (see nfr-budget).
 */
@Component
public class AppRateLimiter {

    private final ConcurrentMap<UUID, Bucket> buckets = new ConcurrentHashMap<>();
    private final LongSupplier nanoTime;

    public AppRateLimiter() {
        this(System::nanoTime);
    }

    AppRateLimiter(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
    }

    public boolean tryAcquire(UUID appId, Integer qpsLimit) {
        if (qpsLimit == null || qpsLimit <= 0) {
            return true;
        }
        long now = nanoTime.getAsLong();
        Bucket bucket = buckets.compute(appId, (id, existing) ->
            existing == null || existing.capacity != qpsLimit ? new Bucket(qpsLimit, now) : existing
        );
        return bucket.tryAcquire(now);
    }

    public void reset(UUID appId) {
        buckets.remove(appId);
    }

    private static final class Bucket {

        private final int capacity;
        private double tokens;
        private long lastRefill;

        private Bucket(int capacity, long now) {
            this.capacity = capacity;
            this.tokens = capacity;
            this.lastRefill = now;
        }

        private synchronized boolean tryAcquire(long now) {
            long elapsed = Math.max(0, now - lastRefill);
            tokens = Math.min(capacity, tokens + (elapsed / 1_000_000_000d) * capacity);
            lastRefill = now;
            if (tokens < 1d) {
                return false;
            }
            tokens -= 1d;
            return true;
        }
    }
}
