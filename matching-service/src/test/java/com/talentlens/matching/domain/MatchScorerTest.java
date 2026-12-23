package com.talentlens.matching.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MatchScorerTest {

    private static final Weights DEFAULTS = weights("0.5", "0.15", "0.2", "0.15");
    private static final List<SkillRequirement> REQUIRED = List.of(skill("java", 5), skill("kafka", 3),
            skill("kubernetes", 2));

    @Test
    void addsUpWeightedComponentsAndExplainsEach() {
        MatchResult result = MatchScorer.score(job(REQUIRED, List.of(skill("docker", 1), skill("aws", 3)), 5),
                candidate("3", "java", "kafka", "docker"), new TextMatch(6, 20), DEFAULTS);

        // 0.5 * 8/10 + 0.15 * 1/4 + 0.2 * 3/5 + 0.15 * 6/10
        assertThat(result.totalScore()).isEqualByComparingTo("64.8");
        assertThat(result.belowThreshold()).isFalse();
        assertThat(result.components().requiredSkills().missing()).containsExactly("kubernetes");
        assertThat(result.explanation()).containsExactly(
                "Matches 2 of 3 required skills (missing: kubernetes).",
                "Has 3 years of experience; the role asks for 5.",
                "Matches 1 of 2 preferred skills (missing: aws).",
                "Resume text is a moderate fit for the job description (6 of 20 key terms).");
    }

    @Test
    void totalFollowsFromTheStoredComponentsAlone() {
        MatchResult result = MatchScorer.score(job(REQUIRED, List.of(), 7), candidate("4.5", "java"),
                new TextMatch(7, 23), DEFAULTS);

        MatchResult.Components c = result.components();
        BigDecimal again = c.requiredSkills().score().multiply(c.requiredSkills().weight())
                .add(c.experience().score().multiply(c.experience().weight()))
                .add(c.textRelevance().score().multiply(c.textRelevance().weight()));
        assertThat(result.totalScore()).isEqualByComparingTo(
                again.movePointRight(2).setScale(1, java.math.RoundingMode.HALF_UP));
    }

    @Test
    void componentsTheJobDoesNotAskForGiveTheirWeightAway() {
        MatchResult result = MatchScorer.score(job(REQUIRED, List.of(), 0),
                candidate("0", "java", "kafka", "kubernetes"), new TextMatch(0, 0), DEFAULTS);

        assertThat(result.totalScore()).isEqualByComparingTo("100");
        assertThat(result.components().preferredSkills().score()).isNull();
        assertThat(result.components().requiredSkills().weight()).isEqualByComparingTo("0.7143");
        assertThat(result.explanation()).hasSize(2);
    }

    @Test
    void worksWhenAllWeightIsOnSomethingTheJobDoesNotAskFor() {
        MatchResult result = MatchScorer.score(job(List.of(), List.of(), 4), candidate("1"), new TextMatch(1, 2),
                weights("0", "1", "0", "0"));

        assertThat(result.totalScore()).isEqualByComparingTo("25");
        assertThat(result.belowThreshold()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"4, 0.8", "5, 1", "30, 1", "0, 0"})
    void moreExperienceThanAskedForEarnsNothingExtra(String years, String score) {
        MatchResult result = MatchScorer.score(job(REQUIRED, List.of(), 5), candidate(years), new TextMatch(0, 1),
                DEFAULTS);

        assertThat(result.components().experience().score()).isEqualByComparingTo(score);
    }

    @ParameterizedTest
    @CsvSource({"2, false", "1, true", "0, true"})
    void flagsCandidatesMissingMoreThanHalfOfTheRequiredSkills(int has, boolean below) {
        List<SkillRequirement> four = List.of(skill("a", 1), skill("b", 1), skill("c", 1), skill("d", 1));
        String[] skills = four.stream().limit(has).map(SkillRequirement::name).toArray(String[]::new);

        assertThat(MatchScorer.score(job(four, List.of(), 0), candidate("0", skills), new TextMatch(0, 1), DEFAULTS)
                .belowThreshold()).isEqualTo(below);
    }

    @Test
    void saysWhenNoExperienceWasFound() {
        assertThat(MatchScorer.score(job(List.of(), List.of(), 3), candidate("0"), new TextMatch(0, 0), DEFAULTS)
                .explanation()).containsExactly("No dated work experience was found in the resume; the role asks for 3.");
    }

    private static JobProfile job(List<SkillRequirement> required, List<SkillRequirement> preferred, int years) {
        return new JobProfile(UUID.randomUUID(), "Job", "Text", required, preferred, years, "OPEN", null, 1);
    }

    private static CandidateProfile candidate(String years, String... skills) {
        return new CandidateProfile(UUID.randomUUID(), UUID.randomUUID(), true, List.of(skills),
                new BigDecimal(years), null, List.of(), "", "1");
    }

    private static SkillRequirement skill(String name, int importance) {
        return new SkillRequirement(name, importance);
    }

    private static Weights weights(String required, String preferred, String experience, String text) {
        return new Weights(new BigDecimal(required), new BigDecimal(preferred), new BigDecimal(experience),
                new BigDecimal(text));
    }
}
