package com.talentlens.evaluation.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What the submitted scorecards of one application say together. Calculated from them whenever it is
 * needed, so it can never be out of date.
 *
 * @param weightedAverage    mean score, 1 to 4; {@code null} without submitted scorecards
 * @param competencyAverages mean rating by competency name
 * @param highDisagreement   the interviewers should talk before anyone relies on the average
 */
public record EvaluationSummary(int submittedCount, int pendingCount, BigDecimal weightedAverage,
                                Map<String, BigDecimal> competencyAverages,
                                Map<Recommendation, Integer> recommendationCounts, boolean highDisagreement) {

    public static EvaluationSummary of(List<Scorecard> submitted, int pendingCount) {
        Map<Recommendation, Integer> recommendations = new EnumMap<>(Recommendation.class);
        for (Recommendation recommendation : Recommendation.values()) {
            recommendations.put(recommendation, 0);
        }
        Map<String, List<BigDecimal>> ratings = new LinkedHashMap<>();
        for (Scorecard scorecard : submitted) {
            recommendations.merge(scorecard.recommendation(), 1, Integer::sum);
            Map<UUID, Integer> given = scorecard.ratings().stream()
                    .collect(Collectors.toMap(Rating::competencyId, Rating::rating));
            for (Competency competency : scorecard.template().competencies()) {
                ratings.computeIfAbsent(competency.name(), name -> new ArrayList<>())
                        .add(BigDecimal.valueOf(given.get(competency.id())));
            }
        }
        Map<String, BigDecimal> averages = new LinkedHashMap<>();
        ratings.forEach((name, values) -> averages.put(name, mean(values)));

        List<BigDecimal> scores = submitted.stream().map(Scorecard::score).toList();
        boolean opposed = recommendations.get(Recommendation.STRONG_NO) > 0
                && recommendations.get(Recommendation.STRONG_YES) > 0;
        return new EvaluationSummary(submitted.size(), pendingCount, scores.isEmpty() ? null : mean(scores), averages,
                recommendations, opposed || deviatesByOne(scores));
    }

    private static BigDecimal mean(List<BigDecimal> values) {
        return sum(values).divide(BigDecimal.valueOf(values.size()), 2, RoundingMode.HALF_UP);
    }

    /**
     * Population standard deviation of at least 1. These scorecards are all there is, not a sample.
     * Written as {@code n × Σx² − (Σx)² ≥ n²} to stay exact, without a square root or rounding.
     */
    private static boolean deviatesByOne(List<BigDecimal> scores) {
        if (scores.isEmpty()) {
            return false;
        }
        BigDecimal n = BigDecimal.valueOf(scores.size());
        BigDecimal squares = sum(scores.stream().map(score -> score.multiply(score)).toList());
        BigDecimal sum = sum(scores);
        return n.multiply(squares).subtract(sum.multiply(sum)).compareTo(n.multiply(n)) >= 0;
    }

    private static BigDecimal sum(List<BigDecimal> values) {
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
