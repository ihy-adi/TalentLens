package com.talentlens.common.events;

import java.util.List;

/**
 * Kafka topics, one per aggregate. Messages are keyed by aggregate ID so events for the same
 * aggregate stay ordered within a partition.
 */
public final class Topics {

    public static final String ATS_JOB = "ats.job";
    public static final String ATS_CANDIDATE = "ats.candidate";
    public static final String ATS_APPLICATION = "ats.application";
    public static final String RESUME = "resume.resume";
    public static final String MATCHING_SCORE = "matching.score";
    public static final String EVALUATION_INTERVIEW = "evaluation.interview";
    public static final String EVALUATION_SCORECARD = "evaluation.scorecard";

    public static final String DEAD_LETTER_SUFFIX = ".DLT";

    public static final List<String> ALL = List.of(
            ATS_JOB, ATS_CANDIDATE, ATS_APPLICATION, RESUME, MATCHING_SCORE, EVALUATION_INTERVIEW,
            EVALUATION_SCORECARD);

    private Topics() {
    }

    public static String deadLetter(String topic) {
        return topic + DEAD_LETTER_SUFFIX;
    }
}
