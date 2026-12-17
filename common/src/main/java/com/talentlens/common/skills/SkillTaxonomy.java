package com.talentlens.common.skills;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Normalizes free-text skill names to canonical names, so "Postgres", "PostgreSQL" and "psql"
 * all become {@code postgresql}. Shared by ats-service (job skills) and resume-service
 * (extraction) so both sides of a match use the same vocabulary.
 */
public class SkillTaxonomy {

    public static final String DEFAULT_RESOURCE = "skills-taxonomy.json";

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final Map<String, Skill> skillsByName;
    private final Map<String, Skill> skillsByAnyKey;

    public SkillTaxonomy(List<Skill> skills) {
        Map<String, Skill> byName = new HashMap<>();
        Map<String, Skill> byAnyKey = new HashMap<>();
        for (Skill skill : skills) {
            String name = key(skill.name());
            if (byName.putIfAbsent(name, skill) != null) {
                throw new IllegalArgumentException("Duplicate skill in taxonomy: " + skill.name());
            }
            register(byAnyKey, name, skill);
            skill.aliases().forEach(alias -> register(byAnyKey, key(alias), skill));
        }
        this.skillsByName = Map.copyOf(byName);
        this.skillsByAnyKey = Map.copyOf(byAnyKey);
    }

    public static SkillTaxonomy loadDefault(JsonMapper jsonMapper) {
        try (InputStream in = SkillTaxonomy.class.getClassLoader().getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(DEFAULT_RESOURCE + " not found on the classpath");
            }
            return new SkillTaxonomy(jsonMapper.readValue(in, new TypeReference<List<Skill>>() { }));
        } catch (IOException ex) {
            throw new UncheckedIOException("Could not read " + DEFAULT_RESOURCE, ex);
        }
    }

    /** @return the canonical skill name, or empty when the text is not a known skill or alias */
    public Optional<String> normalize(String rawSkill) {
        return find(rawSkill).map(Skill::name);
    }

    public Optional<Skill> find(String rawSkill) {
        if (rawSkill == null || rawSkill.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(skillsByAnyKey.get(key(rawSkill)));
    }

    public Collection<Skill> all() {
        return skillsByName.values();
    }

    private static void register(Map<String, Skill> index, String key, Skill skill) {
        Skill existing = index.putIfAbsent(key, skill);
        if (existing != null && existing != skill) {
            throw new IllegalArgumentException(
                    "'" + key + "' is used by both " + existing.name() + " and " + skill.name());
        }
    }

    private static String key(String text) {
        return WHITESPACE.matcher(text.strip().toLowerCase(Locale.ROOT)).replaceAll(" ");
    }
}
