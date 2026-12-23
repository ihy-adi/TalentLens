package com.talentlens.gateway.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class TokenBucketsTest {

    private static final long SECOND = 1_000_000_000L;

    @Test
    void allowsABurstThenTheSteadyRatePerCaller() {
        TokenBuckets buckets = new TokenBuckets(2, 3);
        for (int i = 0; i < 3; i++) {
            assertThat(buckets.take("a", 0)).isZero();
        }
        assertThat(buckets.take("a", 0)).isEqualTo(Duration.ofMillis(500));
        assertThat(buckets.take("b", 0)).isZero();

        assertThat(buckets.take("a", SECOND / 2)).isZero();
        assertThat(buckets.take("a", SECOND / 2)).isPositive();
        // A long pause fills the bucket, but not beyond the burst.
        for (int i = 0; i < 3; i++) {
            assertThat(buckets.take("a", 100 * SECOND)).isZero();
        }
        assertThat(buckets.take("a", 100 * SECOND)).isPositive();
    }

    @Test
    void forgetsTheCallersNotSeenForLongest() {
        TokenBuckets buckets = new TokenBuckets(1, 1);
        buckets.take("first", 0);
        for (int i = 0; i < 10_000; i++) {
            buckets.take("caller-" + i, 0);
        }
        assertThat(buckets.take("first", 0)).isZero();
        assertThat(buckets.take("caller-9999", 0)).isPositive();
    }
}
