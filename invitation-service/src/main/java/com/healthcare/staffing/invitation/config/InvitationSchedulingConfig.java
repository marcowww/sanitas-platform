package com.healthcare.staffing.invitation.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableScheduling
@ConditionalOnProperty(
        name = "sanitas.invitations.expiry-job.enabled",
        havingValue = "true",
        matchIfMissing = true)
public class InvitationSchedulingConfig {

    @Bean
    public TaskScheduler invitationTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("invitation-sched-");
        return scheduler;
    }
}
