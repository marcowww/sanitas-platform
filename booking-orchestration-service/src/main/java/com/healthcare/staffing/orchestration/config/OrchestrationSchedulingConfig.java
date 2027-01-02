package com.healthcare.staffing.orchestration.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnProperty(
        name = "sanitas.shift-requests.repair-job.enabled",
        havingValue = "true",
        matchIfMissing = true)
public class OrchestrationSchedulingConfig {
}
