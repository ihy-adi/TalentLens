package com.talentlens.evaluation.domain;

import java.util.UUID;

/** @param rating 1 (strong no) to 4 (strong yes) */
public record Rating(UUID competencyId, int rating, String evidence) {
}
