package com.talentlens.matching.domain;

/** @param importance 1 (nice) to 5 (essential) */
public record SkillRequirement(String name, int importance) {
}
