package com.talentlens.matching.config;

import com.talentlens.common.jobs.RepeatingJob;
import com.talentlens.matching.application.ScoringWorker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class MatchingConfig {

    @Bean
    RepeatingJob scoringJob(ScoringWorker worker) {
        return new RepeatingJob("Scoring", worker::runNext);
    }
}
