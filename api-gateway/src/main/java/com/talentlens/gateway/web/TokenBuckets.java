package com.talentlens.gateway.web;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Limits requests per caller. Each caller has a bucket of tokens that refills at a steady rate; a
 * request takes one, and an empty bucket means waiting. Buckets of callers not seen for longest are dropped.
 */
class TokenBuckets {

    private static final int MAX_CALLERS = 10_000;

    private final double perSecond;
    private final int burst;
    private final Map<String, Bucket> buckets = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bucket> eldest) {
            return size() > MAX_CALLERS;
        }
    };

    TokenBuckets(double perSecond, int burst) {
        this.perSecond = perSecond;
        this.burst = burst;
    }

    /** @return zero when the request may go on, otherwise how long to wait before trying again */
    synchronized Duration take(String caller, long nowNanos) {
        Bucket bucket = buckets.computeIfAbsent(caller, key -> new Bucket(burst, nowNanos));
        double seconds = Math.max(0, nowNanos - bucket.updated) / 1e9;
        bucket.tokens = Math.min(burst, bucket.tokens + seconds * perSecond);
        bucket.updated = nowNanos;
        if (bucket.tokens >= 1) {
            bucket.tokens--;
            return Duration.ZERO;
        }
        return Duration.ofNanos((long) Math.ceil((1 - bucket.tokens) / perSecond * 1e9));
    }

    private static final class Bucket {

        private double tokens;
        private long updated;

        private Bucket(double tokens, long updated) {
            this.tokens = tokens;
            this.updated = updated;
        }
    }
}
