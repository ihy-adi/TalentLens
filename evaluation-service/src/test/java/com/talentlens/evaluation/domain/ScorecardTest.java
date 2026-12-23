package com.talentlens.evaluation.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.talentlens.common.error.ApiException;
import org.junit.jupiter.api.Test;

class ScorecardTest {

    private static final Competency CODE = competency("Code quality", "0.6");
    private static final Competency DESIGN = competency("Design", "0.4");
    private static final ScorecardTemplate TEMPLATE = template(CODE, DESIGN);

    @Test
    void scoreIsTheWeightedAverageOfTheRatings() {
        Scorecard submitted = draft(InterviewStatus.SCHEDULED)
                .withDraft(List.of(rating(DESIGN, 2, "Missed scaling"), rating(CODE, 4, "Clean")), Recommendation.YES, null)
                .submit(Instant.now());

        assertThat(submitted.score()).isEqualByComparingTo("3.2");
        assertThat(submitted.status()).isEqualTo(ScorecardStatus.SUBMITTED);
        assertThat(submitted.version()).isEqualTo(2);
    }

    @Test
    void submittingListsEverythingThatIsMissing() {
        Scorecard draft = draft(InterviewStatus.SCHEDULED).withDraft(List.of(rating(CODE, 3, " ")), null, null);

        assertThatThrownBy(() -> draft.submit(Instant.now())).isInstanceOf(ApiException.class)
                .hasMessage("Still missing: evidence for 'Code quality', a rating for 'Design', a recommendation.");
    }

    @Test
    void ratingsMustMatchTheTemplate() {
        Scorecard draft = draft(InterviewStatus.SCHEDULED);
        Rating twice = rating(CODE, 3, "x");

        assertThatThrownBy(() -> draft.withDraft(List.of(new Rating(UUID.randomUUID(), 3, "x")), null, null))
                .hasMessageContaining("not part of");
        assertThatThrownBy(() -> draft.withDraft(List.of(twice, twice), null, null))
                .hasMessageContaining("more than once");
    }

    @Test
    void cancelledInterviewsAndSubmittedScorecardsAreClosed() {
        List<Rating> full = List.of(rating(CODE, 3, "x"), rating(DESIGN, 3, "x"));
        Scorecard submitted = draft(InterviewStatus.SCHEDULED).withDraft(full, Recommendation.NO, null)
                .submit(Instant.now());

        assertThatThrownBy(() -> submitted.withDraft(full, Recommendation.YES, null)).hasMessageContaining("cannot be");
        assertThatThrownBy(() -> submitted.submit(Instant.now())).hasMessageContaining("cannot be");
        assertThatThrownBy(() -> draft(InterviewStatus.CANCELLED).withDraft(full, null, null))
                .hasMessageContaining("cancelled");
    }

    @Test
    void templateWeightsAddUpToOneAndNamesAreUnique() {
        TEMPLATE.validate();
        assertThatThrownBy(() -> template(CODE).validate()).hasMessageContaining("they add up to 0.6");
        assertThatThrownBy(() -> template(CODE, competency("code QUALITY", "0.4")).validate())
                .hasMessageContaining("more than once");
    }

    @Test
    void summaryAveragesScorecardsAndCompetencies() {
        EvaluationSummary summary = EvaluationSummary.of(List.of(submitted(4, 3, Recommendation.STRONG_YES),
                submitted(3, 2, Recommendation.NO), submitted(4, 2, Recommendation.YES)), 1);

        assertThat(summary.submittedCount()).isEqualTo(3);
        assertThat(summary.pendingCount()).isEqualTo(1);
        // 3.6, 2.6 and 3.2
        assertThat(summary.weightedAverage()).isEqualByComparingTo("3.13");
        assertThat(summary.competencyAverages().get("Code quality")).isEqualByComparingTo("3.67");
        assertThat(summary.competencyAverages().get("Design")).isEqualByComparingTo("2.33");
        assertThat(summary.recommendationCounts()).containsEntry(Recommendation.STRONG_NO, 0)
                .containsEntry(Recommendation.NO, 1).containsEntry(Recommendation.STRONG_YES, 1);
        assertThat(summary.highDisagreement()).isFalse();
    }

    @Test
    void emptySummaryHasNoAverage() {
        EvaluationSummary summary = EvaluationSummary.of(List.of(), 2);

        assertThat(summary.weightedAverage()).isNull();
        assertThat(summary.competencyAverages()).isEmpty();
        assertThat(summary.highDisagreement()).isFalse();
    }

    @Test
    void disagreementIsADeviationOfOneOrOppositeRecommendations() {
        // 1 and 3 deviate from their mean by exactly 1.
        assertThat(disagree(submitted(1, 1, Recommendation.NO), submitted(3, 3, Recommendation.YES))).isTrue();
        assertThat(disagree(submitted(2, 1, Recommendation.NO), submitted(3, 3, Recommendation.YES))).isFalse();
        assertThat(disagree(submitted(2, 2, Recommendation.STRONG_NO), submitted(3, 3, Recommendation.STRONG_YES)))
                .isTrue();
        assertThat(disagree(submitted(1, 1, Recommendation.STRONG_NO))).isFalse();
    }

    private static boolean disagree(Scorecard... scorecards) {
        return EvaluationSummary.of(List.of(scorecards), 0).highDisagreement();
    }

    private static Scorecard submitted(int code, int design, Recommendation recommendation) {
        return draft(InterviewStatus.SCHEDULED)
                .withDraft(List.of(rating(CODE, code, "x"), rating(DESIGN, design, "x")), recommendation, null)
                .submit(Instant.now());
    }

    private static Scorecard draft(InterviewStatus status) {
        Interview interview = new Interview(UUID.randomUUID(), UUID.randomUUID(), TEMPLATE.jobId(), UUID.randomUUID(),
                null, UUID.randomUUID(), InterviewType.TECHNICAL, Instant.now(), status);
        return new Scorecard(UUID.randomUUID(), interview, TEMPLATE, ScorecardStatus.DRAFT, List.of(), null, null,
                null, null, 0);
    }

    private static Rating rating(Competency competency, int rating, String evidence) {
        return new Rating(competency.id(), rating, evidence);
    }

    private static Competency competency(String name, String weight) {
        return new Competency(UUID.randomUUID(), name, null, null, new BigDecimal(weight));
    }

    private static ScorecardTemplate template(Competency... competencies) {
        return new ScorecardTemplate(UUID.randomUUID(), UUID.randomUUID(), 1, "Test", List.of(competencies));
    }
}
