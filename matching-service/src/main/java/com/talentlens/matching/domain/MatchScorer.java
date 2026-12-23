package com.talentlens.matching.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The match formula, see {@code assets/05-matching-and-scorecards.md}. Deterministic and independent of
 * the other applicants. Bump {@link #VERSION} whenever the same inputs would give a different result.
 */
public final class MatchScorer {

    public static final String VERSION = "v1.0";

    /** Resumes never repeat a whole job description, so covering half of its key terms earns full marks. */
    private static final BigDecimal FULL_TEXT_COVERAGE = new BigDecimal("0.5");
    private static final BigDecimal STRONG_TEXT = new BigDecimal("0.7");
    private static final BigDecimal MODERATE_TEXT = new BigDecimal("0.4");
    private static final int SCALE = 4;

    private MatchScorer() {
    }

    public static MatchResult score(JobProfile job, CandidateProfile candidate, TextMatch text, Weights weights) {
        Set<String> skills = Set.copyOf(candidate.skills());
        BigDecimal required = coverage(job.requiredSkills(), skills);
        BigDecimal preferred = coverage(job.preferredSkills(), skills);
        BigDecimal experience = experience(candidate.totalYearsExperience(), job.minYearsExperience());
        BigDecimal relevance = relevance(text);

        Weights used = redistribute(weights, required != null, preferred != null, relevance != null);
        BigDecimal total = Stream.of(
                        points(required, used.requiredSkills()), points(preferred, used.preferredSkills()),
                        points(experience, used.experience()), points(relevance, used.textRelevance()))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .movePointRight(2).setScale(1, RoundingMode.HALF_UP);

        var components = new MatchResult.Components(
                skills(required, used.requiredSkills(), job.requiredSkills(), skills),
                skills(preferred, used.preferredSkills(), job.preferredSkills(), skills),
                new MatchResult.Experience(experience, used.experience(), candidate.totalYearsExperience(),
                        job.minYearsExperience()),
                new MatchResult.Text(relevance, used.textRelevance(), text.matchedTerms(), text.totalTerms()));
        boolean belowThreshold = components.requiredSkills().missing().size() * 2 > job.requiredSkills().size();
        return new MatchResult(total, belowThreshold, components, explain(components));
    }

    /** Importance-weighted share of the skills the candidate has; {@code null} when none are asked for. */
    private static BigDecimal coverage(List<SkillRequirement> wanted, Set<String> skills) {
        int all = wanted.stream().mapToInt(SkillRequirement::importance).sum();
        int matched = wanted.stream().filter(skill -> skills.contains(skill.name()))
                .mapToInt(SkillRequirement::importance).sum();
        return all == 0 ? null : ratio(BigDecimal.valueOf(matched), BigDecimal.valueOf(all));
    }

    /** No bonus above the minimum: more years are not automatically better. */
    private static BigDecimal experience(BigDecimal years, int required) {
        return required == 0 ? BigDecimal.ONE : ratio(years, BigDecimal.valueOf(required)).min(BigDecimal.ONE);
    }

    private static BigDecimal relevance(TextMatch text) {
        if (text.totalTerms() == 0) {
            return null;
        }
        BigDecimal enough = FULL_TEXT_COVERAGE.multiply(BigDecimal.valueOf(text.totalTerms()));
        return ratio(BigDecimal.valueOf(text.matchedTerms()), enough).min(BigDecimal.ONE);
    }

    /** Components the job says nothing about give their weight to the others, in proportion. */
    private static Weights redistribute(Weights w, boolean required, boolean preferred, boolean text) {
        BigDecimal r = required ? w.requiredSkills() : BigDecimal.ZERO;
        BigDecimal p = preferred ? w.preferredSkills() : BigDecimal.ZERO;
        BigDecimal t = text ? w.textRelevance() : BigDecimal.ZERO;
        BigDecimal sum = r.add(p).add(w.experience()).add(t);
        if (sum.signum() == 0) {
            // All the weight was on components that do not apply; experience always does.
            return new Weights(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ZERO);
        }
        return new Weights(ratio(r, sum), ratio(p, sum), ratio(w.experience(), sum), ratio(t, sum));
    }

    private static MatchResult.Skills skills(BigDecimal score, BigDecimal weight, List<SkillRequirement> wanted,
                                             Set<String> skills) {
        List<String> names = wanted.stream().map(SkillRequirement::name).toList();
        return new MatchResult.Skills(score, weight, names.stream().filter(skills::contains).toList(),
                names.stream().filter(name -> !skills.contains(name)).toList());
    }

    /** One sentence per component that applies, the heaviest first. */
    private static List<String> explain(MatchResult.Components c) {
        return Stream.of(
                        new Reason(c.requiredSkills().weight(), skillsReason(c.requiredSkills(), "required")),
                        new Reason(c.preferredSkills().weight(), skillsReason(c.preferredSkills(), "preferred")),
                        new Reason(c.experience().weight(), experienceReason(c.experience())),
                        new Reason(c.textRelevance().weight(), textReason(c.textRelevance())))
                .filter(reason -> reason.text() != null)
                .sorted(Comparator.comparing(Reason::weight).reversed())
                .map(Reason::text).toList();
    }

    private record Reason(BigDecimal weight, String text) {
    }

    private static String skillsReason(MatchResult.Skills skills, String kind) {
        if (skills.score() == null) {
            return null;
        }
        int total = skills.matched().size() + skills.missing().size();
        String missing = skills.missing().isEmpty() ? "" : " (missing: " + String.join(", ", skills.missing()) + ")";
        return "Matches %d of %d %s skill%s%s.".formatted(skills.matched().size(), total, kind, total == 1 ? "" : "s",
                missing);
    }

    private static String experienceReason(MatchResult.Experience experience) {
        String years = experience.candidateYears().stripTrailingZeros().toPlainString();
        String asks = experience.requiredYears() == 0 ? "the role sets no minimum."
                : "the role asks for " + experience.requiredYears() + ".";
        if (experience.candidateYears().signum() == 0) {
            // Usually a resume whose dates the parser could not read, which a person should check.
            return "No dated work experience was found in the resume; " + asks;
        }
        return "Has %s year%s of experience; %s".formatted(years, years.equals("1") ? "" : "s", asks);
    }

    private static String textReason(MatchResult.Text text) {
        if (text.score() == null) {
            return null;
        }
        String fit = text.score().compareTo(STRONG_TEXT) >= 0 ? "strong"
                : text.score().compareTo(MODERATE_TEXT) >= 0 ? "moderate" : "weak";
        return "Resume text is a %s fit for the job description (%d of %d key terms).".formatted(fit,
                text.matchedTerms(), text.totalTerms());
    }

    private static BigDecimal points(BigDecimal score, BigDecimal weight) {
        return score == null ? BigDecimal.ZERO : score.multiply(weight);
    }

    private static BigDecimal ratio(BigDecimal part, BigDecimal whole) {
        return part.divide(whole, SCALE, RoundingMode.HALF_UP);
    }
}
