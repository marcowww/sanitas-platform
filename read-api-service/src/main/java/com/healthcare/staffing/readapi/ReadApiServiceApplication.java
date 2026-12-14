package com.healthcare.staffing.readapi;

import com.healthcare.staffing.shared.logging.CorrelationIdServletFilter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class ReadApiServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(ReadApiServiceApplication.class, args);
    }

    @Bean
    public CorrelationIdServletFilter correlationIdServletFilter() {
        return new CorrelationIdServletFilter();
    }
}
