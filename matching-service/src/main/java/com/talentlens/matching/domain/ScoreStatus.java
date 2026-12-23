package com.talentlens.matching.domain;

/** {@code STALE} scores are still shown while they are recomputed; {@code FAILED} means no resume was readable. */
public enum ScoreStatus {
    PENDING_RESUME, COMPUTED, STALE, FAILED
}
