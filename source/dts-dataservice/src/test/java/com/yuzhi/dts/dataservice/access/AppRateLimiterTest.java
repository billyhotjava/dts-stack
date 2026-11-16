package com.yuzhi.dts.dataservice.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AppRateLimiterTest {

    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);
    private final AppRateLimiter limiter = new AppRateLimiter(nanos::get);

    @Test
    void noLimitNeverBlocks() {
        UUID app = UUID.randomUUID();
        for (int i = 0; i < 10_000; i++) {
            assertThat(limiter.tryAcquire(app, null)).isTrue();
        }
    }

    @Test
    void capBlocksBurstAndRefillsOverTime() {
        UUID app = UUID.randomUUID();
        assertThat(limiter.tryAcquire(app, 2)).isTrue();
        assertThat(limiter.tryAcquire(app, 2)).isTrue();
        assertThat(limiter.tryAcquire(app, 2)).isFalse();
        nanos.addAndGet(500_000_000L);
        assertThat(limiter.tryAcquire(app, 2)).isTrue();
        assertThat(limiter.tryAcquire(app, 2)).isFalse();
    }

    @Test
    void changedCapStartsFreshBucket() {
        UUID app = UUID.randomUUID();
        assertThat(limiter.tryAcquire(app, 1)).isTrue();
        assertThat(limiter.tryAcquire(app, 1)).isFalse();
        assertThat(limiter.tryAcquire(app, 5)).isTrue();
    }
}
