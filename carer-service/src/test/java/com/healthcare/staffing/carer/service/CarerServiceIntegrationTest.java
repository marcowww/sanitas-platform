package com.healthcare.staffing.carer.service;

import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.carer.dto.CarerResponse;
import com.healthcare.staffing.carer.dto.CarerUpdates;
import com.healthcare.staffing.carer.repository.CarerAvailabilityBlockRepository;
import com.healthcare.staffing.carer.repository.CarerRepository;
import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.error.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DataJpaTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:carer_test_db;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class CarerServiceIntegrationTest {

    @Autowired
    private CarerRepository carerRepository;

    @Autowired
    private CarerAvailabilityBlockRepository availabilityBlockRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void createsCarerBlocksAvailabilityAndRejectsOverlap() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> kafkaTemplate = mock(KafkaTemplate.class);
        CarerService carerService = new CarerService(carerRepository, availabilityBlockRepository, kafkaTemplate);

        Carer carer = carerService.createCarer(
                "Synthetic", "Carer", "synthetic.carer@example.test", "+440000000000",
                "London", "RN", List.of("BLS"), "CITIZEN", 40);

        verify(kafkaTemplate).send(eq("carer-events"), eq(carer.getId().toString()), any());

        UUID bookingId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.of(2027, 4, 1, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 4, 1, 16, 0);

        carerService.blockAvailability(carer.getId(), start, end, bookingId, "synthetic-admin");
        assertEquals(1, carerService.getCarerAvailabilityBlocks(carer.getId()).size());

        DomainConflictException overlap = assertThrows(DomainConflictException.class, () ->
                carerService.blockAvailability(carer.getId(), start.plusHours(1), end.plusHours(1), UUID.randomUUID(), "synthetic-admin"));
        assertTrue(overlap.getMessage().contains("overlapping"));

        assertThrows(DomainValidationException.class, () ->
                carerService.blockAvailability(carer.getId(), end, start, UUID.randomUUID(), "synthetic-admin"));

        CarerUpdates updates = new CarerUpdates();
        updates.setMaxTravelDistance(75);
        updates.setQualifications(List.of("BLS", "ACLS"));
        Carer updated = carerService.updateCarer(carer.getId(), updates, "Relocated");
        assertEquals(75, updated.getMaxTravelDistance());
        entityManager.flush();
        entityManager.clear();

        CarerUpdates secondUpdate = new CarerUpdates();
        secondUpdate.setQualifications(List.of("ICU"));
        carerService.updateCarer(carer.getId(), secondUpdate, "Updated quals");
        entityManager.flush();
        entityManager.clear();

        Carer reloaded = carerRepository.findById(carer.getId()).orElseThrow();
        assertEquals(List.of("ICU"), reloaded.getQualifications());

        PageResponse<CarerResponse> page = carerService.getCarers(0, 10);
        assertEquals(1, page.content().size());
        assertEquals(75, page.content().get(0).maxTravelDistance());

        assertThrows(ResourceNotFoundException.class, () ->
                carerService.unblockAvailability(carer.getId(), UUID.randomUUID(), "synthetic-admin"));
    }
}
