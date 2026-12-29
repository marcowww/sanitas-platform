package com.healthcare.staffing.invitation.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "services")
public class InvitationServiceProperties {

    private ServiceEndpoint bookingService = new ServiceEndpoint();
    private ServiceEndpoint carerService = new ServiceEndpoint();
    private ServiceEndpoint orchestrationService = new ServiceEndpoint();

    public ServiceEndpoint getBookingService() { return bookingService; }
    public void setBookingService(ServiceEndpoint bookingService) { this.bookingService = bookingService; }

    public ServiceEndpoint getCarerService() { return carerService; }
    public void setCarerService(ServiceEndpoint carerService) { this.carerService = carerService; }

    public ServiceEndpoint getOrchestrationService() { return orchestrationService; }
    public void setOrchestrationService(ServiceEndpoint orchestrationService) { this.orchestrationService = orchestrationService; }

    public static class ServiceEndpoint {
        private String baseUrl;
        private long timeout = 5000;

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }

        public long getTimeout() { return timeout; }
        public void setTimeout(long timeout) { this.timeout = timeout; }
    }
}
