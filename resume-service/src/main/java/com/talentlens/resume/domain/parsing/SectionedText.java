package com.talentlens.resume.domain.parsing;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Resume text split into sections by recognizing common headings. */
record SectionedText(List<Line> lines) {

    record Line(Section section, String text) {
    }

    /** The regular expressions here take time quadratic in the line length, so longer lines are cut up. */
    private static final int MAX_LINE = 1_000;
    private static final int MAX_HEADER_LINES = 10;
    private static final int PROSE_WORDS = 12;
    private static final Pattern CONTACT_DETAILS = Pattern.compile("@|\\w\\s*[|•·]\\s*\\S|https?:|www\\.|\\d{5}"
            + "|\\d[\\s().-]{0,2}\\d(?:[\\s().-]{0,2}\\d){6}");
    private static final Pattern HEADING_NOISE = Pattern.compile("[^\\p{L}& ]");

    private static final Pattern CAPITALIZED =
            Pattern.compile("\\W*\\p{Lu}[\\p{L}]*(?:[\\s/&-]+(?:and|of|\\p{Lu}\\p{L}*))*\\W*");
    private static final Pattern EDUCATION_WORD = Pattern.compile("\\b(?:education|academic|qualification|schooling)");

    private static final Map<String, Section> HEADINGS = Map.ofEntries(
            Map.entry("summary", Section.SUMMARY), Map.entry("professional summary", Section.SUMMARY),
            Map.entry("career summary", Section.SUMMARY), Map.entry("profile", Section.SUMMARY),
            Map.entry("objective", Section.SUMMARY), Map.entry("career objective", Section.SUMMARY),
            Map.entry("about me", Section.SUMMARY), Map.entry("about", Section.SUMMARY),
            Map.entry("experience", Section.EXPERIENCE), Map.entry("work experience", Section.EXPERIENCE),
            Map.entry("professional experience", Section.EXPERIENCE), Map.entry("employment", Section.EXPERIENCE),
            Map.entry("employment history", Section.EXPERIENCE), Map.entry("work history", Section.EXPERIENCE),
            Map.entry("career history", Section.EXPERIENCE), Map.entry("internships", Section.EXPERIENCE),
            Map.entry("education", Section.EDUCATION), Map.entry("academic background", Section.EDUCATION),
            Map.entry("academics", Section.EDUCATION), Map.entry("education & training", Section.EDUCATION),
            Map.entry("qualifications", Section.EDUCATION), Map.entry("academic qualifications", Section.EDUCATION),
            Map.entry("skills", Section.SKILLS), Map.entry("technical skills", Section.SKILLS),
            Map.entry("key skills", Section.SKILLS), Map.entry("core skills", Section.SKILLS),
            Map.entry("skills & tools", Section.SKILLS), Map.entry("core competencies", Section.SKILLS),
            Map.entry("technologies", Section.SKILLS), Map.entry("tech stack", Section.SKILLS),
            Map.entry("projects", Section.PROJECTS), Map.entry("personal projects", Section.PROJECTS),
            Map.entry("key projects", Section.PROJECTS), Map.entry("academic projects", Section.PROJECTS),
            Map.entry("certifications", Section.CERTIFICATIONS), Map.entry("certificates", Section.CERTIFICATIONS),
            Map.entry("licenses & certifications", Section.CERTIFICATIONS),
            Map.entry("awards", Section.OTHER), Map.entry("achievements", Section.OTHER),
            Map.entry("publications", Section.OTHER), Map.entry("languages", Section.OTHER),
            Map.entry("interests", Section.OTHER), Map.entry("hobbies", Section.OTHER),
            // Other people's names and contact details: treated like the candidate's own.
            Map.entry("references", Section.HEADER), Map.entry("volunteering", Section.OTHER),
            Map.entry("personal details", Section.HEADER), Map.entry("personal information", Section.HEADER),
            Map.entry("contact", Section.HEADER), Map.entry("contact information", Section.HEADER));

    static SectionedText split(String text) {
        List<Line> lines = new ArrayList<>();
        Section current = Section.HEADER;
        boolean inTopBlock = true;
        int headerLines = 0;
        for (String line : lines(text)) {
            if (line.isEmpty()) {
                continue;
            }
            Section heading = heading(line);
            if (heading != null) {
                current = heading;
                inTopBlock = false;
                continue;
            }
            // Resumes without a "Summary" heading go straight from contact details to prose; without
            // this limit a resume with no headings at all would count as one long header.
            if (inTopBlock && (headerLines == MAX_HEADER_LINES
                    || headerLines > 0 && isProse(line))) {
                current = Section.SUMMARY;
                inTopBlock = false;
            }
            if (inTopBlock) {
                headerLines++;
            }
            lines.add(new Line(current, line));
        }
        return new SectionedText(List.copyOf(lines));
    }

    /** Unifies characters that would defeat the patterns: non-breaking spaces and curly apostrophes. */
    private static List<String> lines(String text) {
        List<String> result = new ArrayList<>();
        for (String raw : text.replaceAll("[\\u00A0\\u2007\\u202F]", " ").replace('\u2019', '\'').split("\\R")) {
            for (int from = 0; from < raw.length(); from += MAX_LINE) {
                result.add(raw.substring(from, Math.min(raw.length(), from + MAX_LINE)).strip());
            }
        }
        return result;
    }

    private static boolean isProse(String line) {
        return line.split("\\s+").length >= PROSE_WORDS && !CONTACT_DETAILS.matcher(line).find();
    }

    List<String> in(Section section) {
        return lines.stream().filter(line -> line.section() == section).map(Line::text).toList();
    }

    private static Section heading(String line) {
        if (line.length() > 40) {
            return null;
        }
        String key = HEADING_NOISE.matcher(line.toLowerCase(Locale.ROOT).replaceAll("\\band\\b", "&"))
                .replaceAll(" ").strip().replaceAll("\\s+", " ");
        Section known = HEADINGS.get(key);
        return known != null ? known : headingByKeyword(line, key);
    }

    /** Variants such as "Educational Qualifications" or "RELEVANT EXPERIENCE": short, capitalized, no job title. */
    private static Section headingByKeyword(String line, String key) {
        String[] words = key.split(" ");
        if (words.length > 4 || !CAPITALIZED.matcher(line).matches() || ExperienceExtractor.isTitle(line)) {
            return null;
        }
        if (EDUCATION_WORD.matcher(key).find()) {
            return Section.EDUCATION;
        }
        return switch (words[words.length - 1]) {
            case "experience", "employment" -> Section.EXPERIENCE;
            case "skills" -> Section.SKILLS;
            case "projects" -> Section.PROJECTS;
            case "certifications" -> Section.CERTIFICATIONS;
            case "references" -> Section.HEADER;
            default -> null;
        };
    }
}
