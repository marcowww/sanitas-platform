package com.healthcare.staffing.orchestration;

import com.healthcare.staffing.shared.logging.CorrelationIdServletFilter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class BookingOrchestrationServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(BookingOrchestrationServiceApplication.class, args);
    }

    @Bean
    public CorrelationIdServletFilter correlationIdServletFilter() {
        return new CorrelationIdServletFilter();
    }
}
