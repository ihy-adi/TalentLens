package com.talentlens.common.skills;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class SkillTaxonomyTest {

    private final SkillTaxonomy taxonomy = SkillTaxonomy.loadDefault(JsonMapper.builder().build());

    @Test
    void normalizesCanonicalNamesAndAliasesCaseAndSpacingInsensitively() {
        assertThat(taxonomy.normalize("PostgreSQL")).contains("postgresql");
        assertThat(taxonomy.normalize("  postgres ")).contains("postgresql");
        assertThat(taxonomy.normalize("Spring   Boot")).contains("spring boot");
        assertThat(taxonomy.normalize("K8s")).contains("kubernetes");
        assertThat(taxonomy.normalize("golang")).contains("go");
    }

    @Test
    void returnsEmptyForUnknownOrBlankInput() {
        assertThat(taxonomy.normalize("underwater basket weaving")).isEmpty();
        assertThat(taxonomy.normalize("  ")).isEmpty();
        assertThat(taxonomy.normalize(null)).isEmpty();
    }

    @Test
    void bundledTaxonomyUsesLowercaseCanonicalNames() {
        assertThat(taxonomy.all()).hasSizeGreaterThan(100)
                .allSatisfy(skill -> assertThat(skill.name()).isEqualTo(skill.name().toLowerCase()));
    }

    @Test
    void rejectsAnAliasClaimedByTwoSkills() {
        List<Skill> skills = List.of(
                new Skill("java", "language", List.of("jvm")),
                new Skill("kotlin", "language", List.of("JVM")));

        assertThatThrownBy(() -> new SkillTaxonomy(skills))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("jvm");
    }
}
