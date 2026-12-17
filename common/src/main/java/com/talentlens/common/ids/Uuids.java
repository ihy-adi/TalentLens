package com.talentlens.common.ids;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * Application-side UUID generation. Version 7 UUIDs (RFC 9562) start with a millisecond timestamp,
 * so primary keys stay roughly time-ordered and index-friendly.
 */
public final class Uuids {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Uuids() {
    }

    public static UUID v7() {
        return v7(System.currentTimeMillis());
    }

    static UUID v7(long epochMillis) {
        long randA = RANDOM.nextInt(1 << 12);
        long randB = RANDOM.nextLong();
        long msb = (epochMillis << 16) | 0x7000L | randA;
        long lsb = (randB & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }
}
