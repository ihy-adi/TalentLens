package com.talentlens.resume.domain.parsing;

import java.time.Clock;
import java.time.YearMonth;

import com.talentlens.common.skills.SkillTaxonomy;

/**
 * Turns resume text into a {@link ParsedProfile} using rules and the skill taxonomy. Deterministic:
 * the same text, date and version always give the same result.
 */
public class ResumeParser {

    /** Bump when extraction rules change, so stored resumes can be found and re-parsed. */
    public static final String VERSION = "1.0.0";

    private final SkillExtractor skills;
    private final ExperienceExtractor experience = new ExperienceExtractor();
    private final EducationExtractor education = new EducationExtractor();
    private final Anonymizer anonymizer = new Anonymizer();
    private final Clock clock;

    public ResumeParser(SkillTaxonomy taxonomy, Clock clock) {
        this.skills = new SkillExtractor(taxonomy);
        this.clock = clock;
    }

    public ParsedProfile parse(String rawText) {
        SectionedText text = SectionedText.split(rawText);
        ExperienceExtractor.Result jobs = experience.extract(text, YearMonth.now(clock));
        var degrees = education.extract(text);
        return new ParsedProfile(rawText, anonymizer.anonymize(text),
                anonymizer.jobTitles(text, jobs.jobs()), skills.extract(text), jobs.totalYears(),
                jobs.jobs(), degrees, EducationExtractor.highest(degrees), VERSION);
    }
}
