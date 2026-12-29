package com.healthcare.staffing.invitation;

import com.healthcare.staffing.shared.logging.CorrelationIdServletFilter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class InvitationServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(InvitationServiceApplication.class, args);
    }

    @Bean
    public CorrelationIdServletFilter correlationIdServletFilter() {
        return new CorrelationIdServletFilter();
    }
}
