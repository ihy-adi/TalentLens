package com.talentlens.matching.domain;

/** How many of the job description's distinct key terms appear in a resume. */
public record TextMatch(int matchedTerms, int totalTerms) {
}
