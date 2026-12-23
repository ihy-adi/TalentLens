package com.talentlens.resume.config;

import java.time.Clock;

import com.talentlens.common.jobs.RepeatingJob;
import com.talentlens.common.skills.SkillTaxonomy;
import com.talentlens.resume.application.ParseWorker;
import com.talentlens.resume.domain.parsing.ResumeParser;
import com.talentlens.resume.infrastructure.FileDeletions;
import com.talentlens.resume.infrastructure.StorageProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StorageProperties.class)
public class ResumeConfig {

    @Bean
    ResumeParser resumeParser(SkillTaxonomy taxonomy) {
        return new ResumeParser(taxonomy, Clock.systemUTC());
    }

    @Bean
    RepeatingJob parsingJob(ParseWorker worker) {
        return new RepeatingJob("Resume parsing", worker::parseNext);
    }

    @Bean
    RepeatingJob fileDeletionJob(FileDeletions deletions) {
        return new RepeatingJob("File deletion", deletions::deleteNext);
    }
}
