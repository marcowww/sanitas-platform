package com.healthcare.staffing.viewmaintenance.eventhandler;

import com.healthcare.staffing.shared.events.carer.CarerUpdated;
import com.healthcare.staffing.shared.events.carer.NewCarer;
import com.healthcare.staffing.viewmaintenance.service.EligibilityRulesEngine;
import com.healthcare.staffing.viewmaintenance.service.ViewProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class CarerEventHandlerTest {
    @Test
    void doesNotLogPersonalDataFromCarerEvent(CapturedOutput output) {
        UUID carerId = UUID.randomUUID();
        var event = new NewCarer(carerId, "FIRST_NAME_PRIVATE_MARKER", "LAST_NAME_PRIVATE_MARKER",
                "EMAIL_PRIVATE_MARKER", "PHONE_PRIVATE_MARKER", "LOCATION_PRIVATE_MARKER",
                "GRADE_PRIVATE_MARKER", List.of("QUALIFICATION_PRIVATE_MARKER"),
                "VISA_STATUS_PRIVATE_MARKER", 20);
        var service = mock(ViewProjectionService.class);
        var record = new ConsumerRecord<String, Object>("carer-events", 0, 0, carerId.toString(), event);
        record.headers().add("X-Correlation-Id", "corr-carer-evt-1".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        new CarerEventHandler(service, new EligibilityRulesEngine()).handleCarerEvent(record);

        org.junit.jupiter.api.Assertions.assertTrue(output.getOut().contains(event.getEventId()));
        assertFalse(output.getOut().contains(carerId.toString()));
        assertFalse(output.getOut().contains("FIRST_NAME_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("LAST_NAME_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("EMAIL_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("PHONE_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("LOCATION_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("GRADE_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("QUALIFICATION_PRIVATE_MARKER"));
        assertFalse(output.getOut().contains("VISA_STATUS_PRIVATE_MARKER"));
        org.junit.jupiter.api.Assertions.assertNull(org.slf4j.MDC.get("correlationId"));
    }

    @Test
    void updatesNumericMaxTravelDistanceAfterJsonRoundTripAndRejectsInvalidType() {
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, "Synthetic", "Nurse", "nurse@example.test", "+440000000001",
                "RN", List.of("BLS"), "London", "CITIZEN", 25);
        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAllBookingIds()).thenReturn(Set.of());

        var original = new CarerUpdated(carerId,
                Map.of("maxTravelDistance", Map.of("old", 25, "new", 60)), "Relocated");
        var mapper = JsonMapper.builder().build();
        var roundTripped = mapper.readValue(mapper.writeValueAsBytes(original), CarerUpdated.class);

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), roundTripped));

        assertEquals(60, projection.getMaxTravelDistance());
        verify(service).storeCarerData(carerId, projection);

        var invalidEvent = new CarerUpdated(carerId,
                Map.of("maxTravelDistance", Map.of("old", 60, "new", "sixty")), "Bad payload");
        assertThrows(IllegalArgumentException.class, () ->
                new CarerEventHandler(service, new EligibilityRulesEngine())
                        .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), invalidEvent)));
    }

    @Test
    void updatesCarerStatusAfterJsonRoundTripAndRecalculatesEligibility() {
        UUID carerId = UUID.randomUUID();
        var projection = new EligibilityRulesEngine.CarerProjection(
                carerId, "Synthetic", "Nurse", "nurse@example.test", "+440000000001",
                "RN", List.of("BLS"), "London", "CITIZEN", 25);
        var service = mock(ViewProjectionService.class);
        when(service.getCarerData(carerId)).thenReturn(projection);
        when(service.getAllBookingIds()).thenReturn(Set.of());

        var original = new CarerUpdated(carerId,
                Map.of("status", Map.of("old", "ACTIVE", "new", "SUSPENDED")), "Suspended");
        var mapper = JsonMapper.builder().build();
        var roundTripped = mapper.readValue(mapper.writeValueAsBytes(original), CarerUpdated.class);

        new CarerEventHandler(service, new EligibilityRulesEngine())
                .handleCarerEvent(new ConsumerRecord<>("carer-events", 0, 0, carerId.toString(), roundTripped));

        assertEquals("SUSPENDED", projection.getStatus());
        verify(service).storeCarerData(carerId, projection);
    }
}
