package com.talentlens.resume.domain.parsing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import com.talentlens.common.skills.SkillTaxonomy;
import com.talentlens.resume.domain.parsing.ParsedProfile.Education;
import com.talentlens.resume.domain.parsing.ParsedProfile.Experience;
import com.talentlens.resume.domain.parsing.ParsedProfile.ExtractedSkill;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class ResumeParserTest {

    private static final String RESUME = """
            Asha Rao
            Pune, India | +91 98765 43210 | asha.rao@example.com | linkedin.com/in/asharao

            Backend engineer who enjoys building reliable event-driven systems for large retail customers worldwide.

            WORK EXPERIENCE
            Senior Backend Engineer | Acme Corp | Mar 2021 - Present
            • Built REST APIs with Java, Spring Boot and Postgres
            • Asha's team moved 40 services to Kubernetes in 2023
            Software Developer, Globex
            06/2018 - 02/2021
            • Wrote Kafka consumers in Java

            Technical Skills:
            Languages: Java, Go, C, SQL
            Tools: Docker, k8s, Kafka

            Education
            B.Tech in Computer Science, State University, 2014 - 2018

            Personal Details
            Date of Birth: 1 Jan 1996
            """;

    private final ResumeParser parser = new ResumeParser(
            SkillTaxonomy.loadDefault(JsonMapper.builder().build()),
            Clock.fixed(Instant.parse("2026-12-22T00:00:00Z"), ZoneOffset.UTC));

    @Test
    void buildsAStructuredProfile() {
        ParsedProfile profile = parser.parse(RESUME);

        assertThat(names(profile)).containsExactlyInAnyOrder("java", "go", "c", "sql", "docker", "kubernetes", "kafka",
                "rest api", "spring boot", "postgresql", "event-driven architecture");
        assertThat(profile.skills()).filteredOn(s -> s.name().equals("java"))
                .extracting(ExtractedSkill::sourceSection, ExtractedSkill::mentionCount)
                .containsExactly(tuple(Section.SKILLS, 3));
        assertThat(profile.experience()).containsExactly(
                new Experience("Acme Corp", "Senior Backend Engineer", LocalDate.of(2021, 3, 1), null),
                new Experience("Globex", "Software Developer", LocalDate.of(2018, 6, 1), LocalDate.of(2021, 2, 28)));
        // June 2018 to December 2026 without a gap: 103 months. The degree's dates do not count.
        assertThat(profile.totalYearsExperience()).isEqualByComparingTo("8.6");
        assertThat(profile.education()).containsExactly(
                new Education("State University", "B.Tech in Computer Science", EducationLevel.BACHELORS,
                        "Computer Science", 2018));
        assertThat(profile.highestEducationLevel()).isEqualTo(EducationLevel.BACHELORS);
        assertThat(profile.rawText()).isEqualTo(RESUME);
    }

    @Test
    void anonymizedTextKeepsTheWorkAndDropsThePerson() {
        String text = parser.parse(RESUME).anonymizedText();

        assertThat(text).contains("Backend engineer who enjoys", "Built REST APIs with Java", "moved 40 services");
        assertThat(text).doesNotContainIgnoringCase("asha").doesNotContainIgnoringCase("rao")
                .doesNotContain("98765", "@", "linkedin", "Pune", "State University", "1996", "2014", "2021", "2023");
    }

    /** The fairness fixture from assets/05-matching-and-scorecards.md. */
    @Test
    void twinResumesDifferingOnlyInIdentityLookTheSameToMatching() {
        ParsedProfile twin = parser.parse(RESUME
                .replace("Asha Rao", "John Smith").replace("Asha's", "John's")
                .replace("asha.rao@example.com", "js@example.org").replace("linkedin.com/in/asharao", "github.com/js")
                .replace("+91 98765 43210", "(212) 555-0142").replace("Pune, India", "New York")
                .replace("State University", "Harvard University").replace("2014 - 2018", "1994 - 1998")
                .replace("1 Jan 1996", "5 May 1975"));
        ParsedProfile original = parser.parse(RESUME);

        assertThat(twin.anonymizedText()).isEqualTo(original.anonymizedText());
        assertThat(twin.skills()).isEqualTo(original.skills());
        assertThat(twin.totalYearsExperience()).isEqualTo(original.totalYearsExperience());
        assertThat(twin.highestEducationLevel()).isEqualTo(original.highestEducationLevel());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Helped the rest of the team go to market",
            "React quickly to incidents",
            "Joined in Spring 2020 and led vitamin C research",
            "Handled express deliveries near the river node",
            "Used JavaScripting and GoLangish tools"})
    void everydayWordsAreNotSkills(String sentence) {
        assertThat(names(parser.parse("Name\nExperience\n" + sentence))).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "Built UIs in React and services in Spring; react,spring",
            "Node.js, C++ and C#.; node.js,c++,c#",
            "Moved from AngularJS to PostgreSQL/Redis; angular,postgresql,redis"})
    void findsSkillsInSentences(String sentence, String expected) {
        assertThat(names(parser.parse("Name\nExperience\nI " + sentence)))
                .containsExactlyInAnyOrder(expected.split(","));
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "Jan 2020 - Mar 2020; 0.3",
            "2015 to 2018; 3.0",
            "January 2020 – december 2020; 1.0",
            "01/2020-06/2021; 1.5",
            "Dec 2025 - Present; 1.1",
            "Jan 2020 - Dec 2021 / Jan 2021 - Dec 2022; 2.0",
            "Mar 2021 - Jan 2019; 0.0",
            "Jan 2030 - Dec 2031; 0.0",
            "no dates here; 0.0"})
    void addsUpYears(String line, String years) {
        assertThat(parser.parse("Name\nExperience\nEngineer " + line).totalYearsExperience())
                .isEqualByComparingTo(years);
    }

    @Test
    void overlappingJobsCountOnce() {
        ParsedProfile profile = parser.parse("""
                Name
                Experience
                Engineer, A, Jan 2018 - Dec 2020
                Consultant, B, Jan 2019 - Dec 2019
                Lead, C, Jul 2020 - Dec 2021
                """);

        assertThat(profile.totalYearsExperience()).isEqualByComparingTo("4.0");
        assertThat(profile.experience()).hasSize(3);
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            "Ph.D. in Physics, X University; DOCTORATE",
            "M.S. Computer Science; MASTERS",
            "MBA, Some School; MASTERS",
            "Bachelor of Arts; BACHELORS",
            "B.E. Mechanical; BACHELORS",
            "Diploma in Design; DIPLOMA",
            "Class XII, CBSE; HIGH_SCHOOL"})
    void recognizesDegrees(String line, EducationLevel level) {
        assertThat(parser.parse("Name\nEducation\n" + line).highestEducationLevel()).isEqualTo(level);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "12 Baker Street, Kothrud, Pune, Maharashtra 411038, India | +91 98765 43210 | a@example.com | x.com/in/a",
            "Date of Birth 1 Jan 1996",
            "Nationality\tIndian Baker",
            "Father\u2019s Name: Baker Rao",
            "Current Address: 12 Baker Street",
            "Portfolio asharao.github.io/baker and stackoverflow.com/users/1/baker",
            "Call +91\u00a098765\u00a043210"})
    void personalDetailsDoNotReachMatching(String line) {
        for (String resume : List.of("Asha Rao\n" + line + "\nExperience\nBuilt things",
                "Asha Rao\nSkills\nJava\n" + line)) {
            assertThat(parser.parse(resume).anonymizedText()).doesNotContainIgnoringCase("baker")
                    .doesNotContain("Pune", "1996", "98765", "Indian");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"Asha Rao, PMP", "Asha Rao | Senior Java Developer", "Senior Java Developer\nAsha Rao"})
    void findsTheNameInCommonFirstLines(String top) {
        String text = parser.parse(top + "\nExperience\nAsha was a Senior Java Developer").anonymizedText();

        assertThat(text).isEqualTo("was a Senior Java Developer");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Educational Qualifications", "EDUCATIONAL BACKGROUND", "Education Details",
            "Academic Details:"})
    void recognizesOtherEducationHeadings(String heading) {
        ParsedProfile profile = parser.parse("Name\nExperience\nEngineer, Acme, Jan 2020 - Dec 2020\n" + heading
                + "\nB.Tech, State University, 2014 - 2018");

        assertThat(profile.totalYearsExperience()).isEqualByComparingTo("1.0");
        assertThat(profile.highestEducationLevel()).isEqualTo(EducationLevel.BACHELORS);
        assertThat(profile.anonymizedText()).doesNotContain("State University");
    }

    @Test
    void refereesAreDropped() {
        assertThat(parser.parse("Name\nSkills\nJava\nReferences\nJohn Smith, CTO").anonymizedText()).isEqualTo("Java");
    }

    @Test
    void jobTitlesAreAnonymizedAndSentencesAreNotTitles() {
        ParsedProfile profile = parser.parse("""
                Asha Rao
                Experience
                Engineer Asha Rao | Acme | Jan 2020 - Dec 2020
                Lead engineer reporting to the manager John Smith john@acme.com since Jan 2021 - Dec 2021
                """);

        assertThat(profile.anonymizedJobTitles()).containsExactly("Engineer");
    }

    /** Each of these took minutes, or overflowed the stack, when lines were not limited. */
    @ParameterizedTest
    @ValueSource(strings = {"a", "!", "a-", "a.", "1 ", " ", "a@", "(", "Jan 20"})
    void craftedLongLinesDoNotStallTheParser(String unit) {
        String line = unit.repeat(100_000 / unit.length()) + "x";

        assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> parser.parse("Name\nExperience\nJan 2020 - Dec 2020 " + line + "\nEducation\n" + line));
    }

    @Test
    void survivesTextWithoutAnyStructure() {
        ParsedProfile profile = parser.parse("just some words");

        assertThat(profile.skills()).isEmpty();
        assertThat(profile.experience()).isEmpty();
        assertThat(profile.highestEducationLevel()).isNull();
    }

    private static List<String> names(ParsedProfile profile) {
        return profile.skills().stream().map(ExtractedSkill::name).toList();
    }
}
