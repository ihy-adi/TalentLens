package com.talentlens.resume.domain.parsing;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.talentlens.resume.domain.parsing.ParsedProfile.Experience;
import com.talentlens.resume.domain.parsing.SectionedText.Line;

/**
 * Produces the text that matching may see. Keeps what describes the work and drops what identifies
 * the person or stands in for age or background: the header block, the candidate's name, contact
 * details, personal-details lines, dates, and the whole education section (school names and
 * graduation years; the education level travels separately).
 *
 * <p>Rule-based, so it cannot catch everything, for example a nickname inside a sentence.
 */
class Anonymizer {

    private static final int MAX_CONTACT_WORDS = 25;
    private static final Pattern EMAIL = Pattern.compile("[\\p{L}\\p{N}._%+-]+@[\\p{L}\\p{N}.-]+\\.\\p{L}{2,}");
    // A bare domain needs a path or a known profile site, so names like "Socket.io" stay.
    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+"
            + "|\\b(?:[a-z0-9-]+\\.){1,5}(?:com|net|org|io|dev|me|in|co|ai|app|edu|info|uk|us|xyz|tech|page|site)/\\S*"
            + "|\\b(?:[a-z0-9-]+\\.){0,5}(?:linkedin|github|gitlab|medium|twitter|facebook|instagram|behance)"
            + "\\.(?:com|net|io)\\b\\S*");
    private static final Pattern PHONE = Pattern.compile("(?<![\\p{L}\\p{N}])\\+?\\(?\\d(?:[\\s().-]{0,2}\\d){8,14}(?!\\d)");
    // Labels that are never the start of a sentence, whatever follows them.
    private static final Pattern PERSONAL_LABEL = Pattern.compile("(?i)^\\W*(?:date of birth|d\\.?o\\.?b\\b|birth ?date"
            + "|gender|sex|nationality|citizenship|marital status|religion|(?:father|mother|spouse)'?s? name|passport)\\b.*");
    // Labels that are also ordinary words, so they need a separator.
    private static final Pattern PERSONAL_LINE = Pattern.compile("(?i)^\\W*(?:(?:current|permanent|home|present"
            + "|residential|postal|mailing|my)\\s+)?(?:age|address|phone|mobile|e-?mail|contact)\\b"
            + "\\s*(?:no\\.?|number)?\\s*(?:[:\\-–\\t]|\\s{2,}).*");
    private static final Pattern YEAR = Pattern.compile("(?<![\\p{L}\\p{N}])(?:19|20)\\d{2}(?![\\p{L}\\p{N}])");
    private static final Pattern NAME = Pattern.compile("[\\p{L}.'’-]+(?:\\s+[\\p{L}.'’-]+){0,4}");
    private static final Pattern NAME_END = Pattern.compile("\\s*[,|•·(\\t].*");
    private static final Pattern TITLE_PREFIX = Pattern.compile("(?i)^(resume|curriculum vitae|cv)\\b.*");

    String anonymize(SectionedText text) {
        Pattern name = candidateName(text.in(Section.HEADER));
        return text.lines().stream()
                .filter(line -> line.section() != Section.HEADER && line.section() != Section.EDUCATION)
                .map(Line::text)
                .filter(line -> !isPersonal(line))
                .map(line -> clean(line, name))
                .filter(line -> !line.isBlank())
                .collect(Collectors.joining("\n"));
    }

    private static boolean isPersonal(String line) {
        return PERSONAL_LABEL.matcher(line).matches() || PERSONAL_LINE.matcher(line).matches()
                || isContactLine(line);
    }

    /** A short line with an email address or phone number usually holds the postal address as well. */
    private static boolean isContactLine(String line) {
        return line.split("\\s+").length <= MAX_CONTACT_WORDS
                && (EMAIL.matcher(line).find() || PHONE.matcher(line).find());
    }

    /** Job titles in resume order, cleaned like the text and without duplicates. */
    List<String> jobTitles(SectionedText text, List<Experience> jobs) {
        Pattern name = candidateName(text.in(Section.HEADER));
        return jobs.stream().map(Experience::title).filter(Objects::nonNull)
                .map(title -> clean(title, name))
                .filter(title -> !title.isBlank())
                .distinct().toList();
    }

    private static String clean(String line, Pattern name) {
        String result = EMAIL.matcher(line).replaceAll(" ");
        result = URL.matcher(result).replaceAll(" ");
        // Before phone numbers: "2015 - 2018" would otherwise look like part of one.
        result = YEAR.matcher(DateRange.removeAll(result)).replaceAll(" ");
        result = PHONE.matcher(result).replaceAll(" ");
        if (name != null) {
            result = name.matcher(result).replaceAll(" ");
        }
        return result.replaceAll("\\s+", " ").strip();
    }

    private static Pattern candidateName(List<String> header) {
        List<String> parts = header.stream()
                .filter(line -> !TITLE_PREFIX.matcher(line).matches())
                .map(line -> NAME_END.matcher(line).replaceFirst("")) // "Asha Rao, PMP | Pune"
                // Some resumes start with the job title; its words must not be removed everywhere.
                .filter(line -> NAME.matcher(line).matches() && !ExperienceExtractor.isTitle(line))
                .limit(1)
                .flatMap(line -> Stream.of(line.split("\\s+")))
                .filter(part -> part.replaceAll("[^\\p{L}]", "").length() > 1)
                .map(Pattern::quote)
                .toList();
        return parts.isEmpty() ? null : Pattern.compile("(?<![\\p{L}\\p{N}])(?:" + String.join("|", parts)
                + ")(?:'s|’s)?(?![\\p{L}\\p{N}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }
}
