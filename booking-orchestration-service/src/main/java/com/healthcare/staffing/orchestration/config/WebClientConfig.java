package com.healthcare.staffing.orchestration.config;

import com.healthcare.staffing.shared.logging.CorrelationIds;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class WebClientConfig {

    @Bean
    public WebClient.Builder webClientBuilder() {
        return WebClient.builder()
                .filter((request, next) -> next.exchange(
                        ClientRequest.from(request)
                                .headers(headers -> headers.set(
                                        CorrelationIds.HEADER_NAME,
                                        CorrelationIds.currentOrGenerate()))
                                .build()));
    }
}
