package com.healthcare.staffing.booking.config;

import com.healthcare.staffing.shared.logging.CorrelationIds;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
public class ShiftRequestConfig {

    /** One thread and a short queue: what doesn't fit is sent by the upkeep job. */
    @Bean
    public ThreadPoolTaskExecutor openMarkExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("open-mark-");
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(500);
        executor.setTaskDecorator(ShiftRequestConfig::keepCorrelationId);
        return executor;
    }

    private static Runnable keepCorrelationId(Runnable task) {
        String correlationId = MDC.get(CorrelationIds.MDC_KEY);
        return () -> {
            if (correlationId != null) {
                MDC.put(CorrelationIds.MDC_KEY, correlationId);
            }
            try {
                task.run();
            } finally {
                MDC.remove(CorrelationIds.MDC_KEY);
            }
        };
    }

    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "sanitas.shift-requests.upkeep-enabled", havingValue = "true", matchIfMissing = true)
    static class Upkeep {
    }
}
