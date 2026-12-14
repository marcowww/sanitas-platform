package com.healthcare.staffing.carer;

import com.healthcare.staffing.shared.logging.CorrelationIdServletFilter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.EnableKafka;

@SpringBootApplication
@EnableKafka
public class CarerServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(CarerServiceApplication.class, args);
    }

    @Bean
    public CorrelationIdServletFilter correlationIdServletFilter() {
        return new CorrelationIdServletFilter();
    }
}
