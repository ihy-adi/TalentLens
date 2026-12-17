package com.talentlens.common.skills;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration(afterName = "org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration")
@ConditionalOnClass(JsonMapper.class)
public class SkillTaxonomyAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public SkillTaxonomy skillTaxonomy(JsonMapper jsonMapper) {
        return SkillTaxonomy.loadDefault(jsonMapper);
    }
}
