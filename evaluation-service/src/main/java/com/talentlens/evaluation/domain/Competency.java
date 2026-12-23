package com.talentlens.evaluation.domain;

import java.math.BigDecimal;
import java.util.UUID;

/** @param ratingGuide what each rating from 1 to 4 means for this competency */
public record Competency(UUID id, String name, String description, String ratingGuide, BigDecimal weight) {
}
