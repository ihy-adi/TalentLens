package com.talentlens.evaluation.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.talentlens.common.error.ApiException;

/**
 * One interviewer's feedback. A draft may be incomplete; submitting requires a rating with evidence for
 * every competency and a recommendation.
 *
 * @param score weighted average of the ratings, set when submitted
 */
public record Scorecard(UUID id, Interview interview, ScorecardTemplate template, ScorecardStatus status,
                        List<Rating> ratings, Recommendation recommendation, String summary, BigDecimal score,
                        Instant submittedAt, long version) {

    public Scorecard {
        ratings = List.copyOf(ratings);
    }

    public boolean isSubmitted() {
        return status == ScorecardStatus.SUBMITTED;
    }

    public Scorecard withDraft(List<Rating> newRatings, Recommendation newRecommendation, String newSummary) {
        requireOpen();
        Set<UUID> known = template.competencies().stream().map(Competency::id).collect(Collectors.toSet());
        Set<UUID> seen = new HashSet<>();
        for (Rating rating : newRatings) {
            if (!known.contains(rating.competencyId())) {
                throw ApiException.businessRule("unknown-competency", "Unknown competency",
                        "Competency " + rating.competencyId() + " is not part of this scorecard's template.");
            }
            if (!seen.add(rating.competencyId())) {
                throw ApiException.businessRule("duplicate-rating", "Duplicate rating",
                        "Competency " + rating.competencyId() + " is rated more than once.");
            }
        }
        return new Scorecard(id, interview, template, status, newRatings, newRecommendation, newSummary, null, null,
                version + 1);
    }

    public Scorecard submit(Instant now) {
        requireOpen();
        Map<UUID, Rating> byCompetency = ratings.stream()
                .collect(Collectors.toMap(Rating::competencyId, Function.identity()));
        List<String> missing = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Competency competency : template.competencies()) {
            Rating rating = byCompetency.get(competency.id());
            if (rating == null) {
                missing.add("a rating for '" + competency.name() + "'");
            } else if (rating.evidence() == null || rating.evidence().isBlank()) {
                missing.add("evidence for '" + competency.name() + "'");
            } else {
                total = total.add(competency.weight().multiply(BigDecimal.valueOf(rating.rating())));
            }
        }
        if (recommendation == null) {
            missing.add("a recommendation");
        }
        if (!missing.isEmpty()) {
            throw ApiException.businessRule("incomplete-scorecard", "Incomplete scorecard",
                    "Still missing: " + String.join(", ", missing) + ".");
        }
        return new Scorecard(id, interview, template, ScorecardStatus.SUBMITTED, ratings, recommendation, summary,
                total, now, version + 1);
    }

    private void requireOpen() {
        if (isSubmitted()) {
            throw ApiException.businessRule("scorecard-submitted", "Scorecard is submitted",
                    "A submitted scorecard cannot be changed.");
        }
        if (interview.status() == InterviewStatus.CANCELLED) {
            throw ApiException.businessRule("interview-cancelled", "Interview is cancelled",
                    "A cancelled interview takes no feedback.");
        }
    }
}
