package com.talentlens.resume.domain.parsing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import com.talentlens.resume.domain.parsing.ParsedProfile.Experience;

/** Finds jobs by their date ranges and adds up the time worked. */
class ExperienceExtractor {

    private static final Pattern TITLE = Pattern.compile("\\b(engineer|developer|programmer|architect|manager|lead"
            + "|analyst|consultant|administrator|admin|intern|trainee|designer|scientist|specialist|director|head"
            + "|officer|tester|sre|sde|cto|ceo|founder|associate|coordinator|technician)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PART_SEPARATOR = Pattern.compile("\\s+at\\s+|\\s*[|•·,\\t]\\s*|\\s+[-–—@]\\s+|\\s{3,}");
    private static final Pattern EDGE_NOISE = Pattern.compile("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N}.)+#]+$");
    private static final int MAX_HEADLINE = 120;
    private static final int MAX_TITLE_WORDS = 8;

    record Result(List<Experience> jobs, BigDecimal totalYears) {
    }

    Result extract(SectionedText text, YearMonth now) {
        List<String> lines = text.in(Section.EXPERIENCE);
        List<Optional<DateRange>> ranges = lines.stream().map(line -> DateRange.find(line, now)).toList();
        List<DateRange> periods = new ArrayList<>();
        List<Experience> jobs = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (ranges.get(i).isEmpty()) {
                continue;
            }
            DateRange range = ranges.get(i).get();
            periods.add(range);
            String line = lines.get(i);
            List<String> parts = new ArrayList<>(
                    parts(line.substring(0, range.position()) + "\t" + line.substring(range.positionEnd())));
            // Title and company are often split over the lines around the dates.
            if (parts.size() < 2 && i > 0 && ranges.get(i - 1).isEmpty() && isHeadline(lines.get(i - 1))) {
                parts.addAll(0, parts(lines.get(i - 1)));
            }
            if (parts.size() < 2 && i + 1 < lines.size() && ranges.get(i + 1).isEmpty()
                    && isHeadline(lines.get(i + 1))) {
                parts.addAll(parts(lines.get(i + 1)));
            }
            String title = parts.stream().filter(ExperienceExtractor::isTitle).findFirst().orElse(null);
            String company = parts.stream().filter(part -> !part.equals(title)).findFirst().orElse(null);
            jobs.add(new Experience(company, title, range.startDate(), range.endDate()));
        }
        return new Result(List.copyOf(jobs), totalYears(periods));
    }

    /** Overlapping jobs count once. */
    private static BigDecimal totalYears(List<DateRange> periods) {
        long months = 0;
        YearMonth countedUntil = null;
        for (DateRange period : periods.stream().sorted(Comparator.comparing(DateRange::start)).toList()) {
            YearMonth from = countedUntil != null && countedUntil.isAfter(period.start())
                    ? countedUntil : period.start();
            if (from.isBefore(period.end())) {
                months += ChronoUnit.MONTHS.between(from, period.end());
                countedUntil = period.end();
            }
        }
        return BigDecimal.valueOf(months).divide(BigDecimal.valueOf(12), 1, RoundingMode.HALF_UP);
    }

    /** Contains a word such as "engineer" and is short enough to be a title rather than a sentence. */
    static boolean isTitle(String text) {
        return TITLE.matcher(text).find() && text.split("\\s+").length <= MAX_TITLE_WORDS;
    }

    private static boolean isHeadline(String line) {
        return line.length() <= MAX_HEADLINE && Character.isLetterOrDigit(line.charAt(0)) && !line.endsWith(".");
    }

    private static List<String> parts(String text) {
        List<String> parts = new ArrayList<>();
        for (String part : PART_SEPARATOR.split(text)) {
            String clean = EDGE_NOISE.matcher(part).replaceAll("").strip();
            if (!clean.isEmpty()) {
                parts.add(clean);
            }
        }
        return parts;
    }
}
