package com.talentlens.common.skills;

import java.util.List;

/**
 * @param name     canonical, lowercase skill name stored everywhere (job skills, resume skills, index)
 * @param category coarse grouping such as {@code language} or {@code database}
 * @param aliases  alternative spellings that normalize to {@code name}
 */
public record Skill(String name, String category, List<String> aliases) {

    public Skill {
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
    }
}
