package com.talentlens.resume.domain.parsing;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.talentlens.common.skills.SkillTaxonomy;
import com.talentlens.resume.domain.parsing.ParsedProfile.ExtractedSkill;
import com.talentlens.resume.domain.parsing.SectionedText.Line;

/** Finds taxonomy skills in resume text. */
class SkillExtractor {

    /** Too short or common to trust in running text: counted only as a whole item of a skills list. */
    private static final Set<String> LIST_ITEM_ONLY = Set.of("c", "r", "go", "sh", "ts", "js", "ml", "eda");

    /** Also everyday words: outside a skills list they must be capitalized and not start the line. */
    private static final Set<String> EVERYDAY_WORDS = Set.of("rest", "express", "react", "swift", "spring", "node",
            "flask", "helm", "dart", "rust", "ruby", "containers", "lambda", "spark", "snowflake", "jest", "pulsar",
            "cypress", "elixir", "oracle");

    private static final Pattern LIST_SEPARATOR = Pattern.compile("[,;|/•·●▪()\\[\\]\\t:]|\\s[-–—]\\s|\\sand\\s|\\s&\\s");
    private static final Pattern BULLET = Pattern.compile("^[\\s•·●▪*\\-–—]+");
    private static final Pattern YEAR_NEXT = Pattern.compile("^\\W{0,2}(19|20)\\d{2}\\b");

    private final SkillTaxonomy taxonomy;
    private final Pattern anySkill;

    SkillExtractor(SkillTaxonomy taxonomy) {
        this.taxonomy = taxonomy;
        // Longest first, so "spring boot" wins over "spring" and "node.js" over "node".
        String names = taxonomy.all().stream()
                .flatMap(skill -> Stream.concat(Stream.of(skill.name()), skill.aliases().stream()))
                .map(name -> name.toLowerCase(Locale.ROOT))
                .filter(name -> !LIST_ITEM_ONLY.contains(name))
                .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
                .map(name -> Pattern.quote(name).replace(" ", "\\E\\s+\\Q"))
                .collect(Collectors.joining("|"));
        // "+", "#" and "x." are part of names such as C++, C# and Node.js, so they count as word characters.
        this.anySkill = Pattern.compile("(?<![\\p{L}\\p{N}+#]|[\\p{L}\\p{N}]\\.)(?:" + names + ")(?![\\p{L}\\p{N}+#])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    List<ExtractedSkill> extract(SectionedText text) {
        Map<String, Hits> found = new HashMap<>();
        for (Line line : text.lines()) {
            if (line.section() == Section.HEADER) {
                continue;
            }
            Matcher matcher = anySkill.matcher(line.text());
            while (matcher.find()) {
                if (isSkillMention(line, matcher)) {
                    record(found, matcher.group(), line.section());
                }
            }
            if (line.section() == Section.SKILLS) {
                for (String item : LIST_SEPARATOR.split(line.text())) {
                    String name = BULLET.matcher(item).replaceFirst("").strip().replaceFirst("\\.$", "");
                    if (LIST_ITEM_ONLY.contains(name.toLowerCase(Locale.ROOT))) {
                        record(found, name, Section.SKILLS);
                    }
                }
            }
        }
        return found.entrySet().stream()
                .map(e -> new ExtractedSkill(e.getKey(), e.getValue().confidence(), e.getValue().section,
                        e.getValue().count))
                .sorted(Comparator.comparing(ExtractedSkill::confidence).reversed()
                        .thenComparing(ExtractedSkill::name))
                .toList();
    }

    private static boolean isSkillMention(Line line, Matcher matcher) {
        String mention = matcher.group();
        String word = mention.toLowerCase(Locale.ROOT);
        if (line.section() == Section.SKILLS || !EVERYDAY_WORDS.contains(word)) {
            return true;
        }
        String before = BULLET.matcher(line.text().substring(0, matcher.start())).replaceFirst("");
        String after = line.text().substring(matcher.end());
        if (word.equals("rest")) {
            return mention.equals("REST");
        }
        return Character.isUpperCase(mention.charAt(0)) && !before.isBlank()
                && !YEAR_NEXT.matcher(after).find(); // "Spring 2020" is a date
    }

    private void record(Map<String, Hits> found, String mention, Section section) {
        taxonomy.normalize(mention).ifPresent(
                name -> found.computeIfAbsent(name, key -> new Hits()).add(section));
    }

    private static final class Hits {

        private int count;
        private Section section;

        void add(Section mentionedIn) {
            count++;
            if (section == null || base(mentionedIn) > base(section)) {
                section = mentionedIn;
            }
        }

        /** Starts from how reliable the section is; each further mention adds a little, up to 0.99. */
        BigDecimal confidence() {
            return BigDecimal.valueOf(Math.min(99, base(section) + 2 * (count - 1)), 2);
        }

        private static int base(Section section) {
            return switch (section) {
                case SKILLS -> 90;
                case EXPERIENCE, PROJECTS, CERTIFICATIONS -> 80;
                default -> 60;
            };
        }
    }
}
