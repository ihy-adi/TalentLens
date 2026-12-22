package com.talentlens.resume.domain.parsing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.talentlens.resume.domain.parsing.ParsedProfile.Education;

/** Finds degrees in the education section, each with the nearest institution and year. */
class EducationExtractor {

    // Checked in this order. Abbreviations are case-sensitive where they are also words ("be", "me", "ma").
    private static final Map<EducationLevel, Pattern> DEGREES = new LinkedHashMap<>();

    static {
        DEGREES.put(EducationLevel.DOCTORATE, Pattern.compile("(?i:\\bph\\.?\\s?d\\b\\.?|\\bdoctorate\\b|\\bdoctor of\\b)"));
        DEGREES.put(EducationLevel.MASTERS, Pattern.compile("(?i:\\bmaster(?:'s|s)?\\b|\\bm\\.?\\s?tech\\b|\\bm\\.?sc\\b"
                + "|\\bmba\\b|\\bmca\\b)|\\bM\\.?S\\b\\.?|\\bM\\.?E\\b\\.?|\\bM\\.?A\\b\\.?|\\bM\\.?Com\\b"));
        DEGREES.put(EducationLevel.BACHELORS, Pattern.compile("(?i:\\bbachelor(?:'s|s)?\\b|\\bb\\.?\\s?tech\\b|\\bb\\.?sc\\b"
                + "|\\bbba\\b|\\bbca\\b)|\\bB\\.?S\\b\\.?|\\bB\\.?E\\b\\.?|\\bB\\.?A\\b\\.?|\\bB\\.?Com\\b"));
        DEGREES.put(EducationLevel.DIPLOMA, Pattern.compile("(?i:\\bdiploma\\b|\\bassociate(?:'s)? degree\\b)"));
        DEGREES.put(EducationLevel.HIGH_SCHOOL, Pattern.compile("(?i:\\bhigh school\\b|\\bsecondary\\b|\\bcbse\\b"
                + "|\\bicse\\b|\\bhsc\\b|\\bssc\\b|\\b(?:class )?(?:xii|12th|10th)\\b)"));
    }

    private static final Pattern INSTITUTION = Pattern.compile(
            "(?i)\\b(university|college|institute|institution|school|academy|polytechnic|iit|nit|iiit|bits)\\b");
    private static final Pattern YEAR = Pattern.compile("(?<!\\d)(?:19|20)\\d{2}(?!\\d)");
    private static final Pattern PART_SEPARATOR = Pattern.compile("\\s*[|•·,\\t]\\s*|\\s+[-–—]\\s+|\\s{3,}");

    List<Education> extract(SectionedText text) {
        List<String> lines = text.in(Section.EDUCATION);
        List<Integer> degreeLines = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (level(lines.get(i)) != null) {
                degreeLines.add(i);
            }
        }
        List<Education> result = new ArrayList<>();
        for (int d = 0; d < degreeLines.size(); d++) {
            int at = degreeLines.get(d);
            int next = d + 1 < degreeLines.size() ? degreeLines.get(d + 1) : lines.size();
            int previous = d > 0 ? degreeLines.get(d - 1) : -1;
            // Look on the degree's own line, then below it, then on the line above.
            List<String> nearby = new ArrayList<>(lines.subList(at, Math.min(next, at + 3)));
            if (at - 1 > previous) {
                nearby.add(lines.get(at - 1));
            }
            String line = lines.get(at);
            EducationLevel level = level(line);
            String degree = part(line, DEGREES.get(level));
            result.add(new Education(institution(nearby), degree, level, fieldOfStudy(degree), lastYear(nearby)));
        }
        return List.copyOf(result);
    }

    static EducationLevel highest(List<Education> education) {
        return education.stream().map(Education::level).max(Comparator.naturalOrder()).orElse(null);
    }

    /** "B.Tech in Computer Science" gives "Computer Science"; other forms are left empty. */
    private static String fieldOfStudy(String degree) {
        int in = degree == null ? -1 : degree.lastIndexOf(" in ");
        return in < 0 ? null : degree.substring(in + 4).strip();
    }

    private static EducationLevel level(String line) {
        return DEGREES.entrySet().stream()
                .filter(entry -> entry.getValue().matcher(line).find())
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    private static String institution(List<String> lines) {
        return lines.stream().map(line -> part(line, INSTITUTION)).filter(part -> part != null)
                .findFirst().orElse(null);
    }

    private static Integer lastYear(List<String> lines) {
        for (String line : lines) {
            Matcher matcher = YEAR.matcher(line);
            Integer year = null;
            while (matcher.find()) {
                year = Integer.valueOf(matcher.group());
            }
            if (year != null) {
                return year;
            }
        }
        return null;
    }

    private static String part(String line, Pattern wanted) {
        for (String part : PART_SEPARATOR.split(line)) {
            if (wanted.matcher(part).find()) {
                return YEAR.matcher(part).replaceAll("").replaceAll("[\\s(–—-]+$|\\(\\s*\\)", "").strip();
            }
        }
        return null;
    }
}
