package com.healthcare.staffing.viewmaintenance.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
class EligibilityRulesEngineTest {

    private static final UUID ORG_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ORG_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private EligibilityRulesEngine eligibilityRulesEngine;

    @BeforeEach
    void setUp() {
        eligibilityRulesEngine = new EligibilityRulesEngine();
    }

    @Test
    void isCarerEligibleForBooking_SameGradeAndQualifications_ShouldReturnTrue() {
        // Arrange
        EligibilityRulesEngine.CarerProjection carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "carer@example.test", "000", "RN",
                List.of("BLS", "ACLS"), "London", "CITIZEN", 50
        );

        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null,
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(1).plusHours(8)
        );

        // Act
        boolean result = eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking);

        // Assert
        assertTrue(result);
    }

    @Test
    void isCarerEligibleForBooking_CrossOrgOrMissingOrg_ShouldFailClosed() {
        EligibilityRulesEngine.CarerProjection carerOrgA = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "carer@example.test", "000", "RN",
                List.of("BLS"), "London", "CITIZEN", 50);
        EligibilityRulesEngine.BookingProjection bookingOrgB = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_B, UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null,
                LocalDateTime.of(2027, 1, 1, 8, 0), LocalDateTime.of(2027, 1, 1, 16, 0));
        EligibilityRulesEngine.BookingProjection bookingNoOrg = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null,
                LocalDateTime.of(2027, 1, 1, 8, 0), LocalDateTime.of(2027, 1, 1, 16, 0));

        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(carerOrgA, bookingOrgB));
        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(carerOrgA, bookingNoOrg));
    }

    @Test
    void isCarerEligibleForBooking_DifferentGrade_ShouldReturnFalse() {
        // Arrange
        EligibilityRulesEngine.CarerProjection carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), "Test", "Carer", "carer@example.test", "000", "HCA",
                List.of("BLS"), "London", "CITIZEN", 50
        );

        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null,
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(1).plusHours(8)
        );

        // Act
        boolean result = eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking);

        // Assert
        assertFalse(result);
    }

    @Test
    void isCarerEligibleForBooking_MissingRequiredQualification_ShouldReturnFalse() {
        // Arrange
        EligibilityRulesEngine.CarerProjection carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), "Test", "Carer", "carer@example.test", "000", "RN",
                List.of("BLS"), "London", "CITIZEN", 50
        );

        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS", "ACLS"), "London", null,
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(1).plusHours(8)
        );

        // Act
        boolean result = eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking);

        // Assert
        assertFalse(result);
    }

    @Test
    void isCarerEligibleForBooking_NoRequiredQualifications_ShouldAcceptCarerWithoutQualifications() {
        EligibilityRulesEngine.CarerProjection carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "carer@example.test", "000", "RN",
                null, "London", "CITIZEN", 50
        );
        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of(), "London", null, LocalDateTime.of(2027, 1, 1, 8, 0),
                LocalDateTime.of(2027, 1, 1, 16, 0)
        );

        assertTrue(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));
    }

    @Test
    void isCarerEligibleForBooking_UnsupportedVisaStatus_ShouldReturnFalse() {
        EligibilityRulesEngine.CarerProjection carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), "Test", "Carer", "carer@example.test", "000", "RN",
                List.of("BLS"), "London", "UNKNOWN", 50
        );
        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null, LocalDateTime.of(2027, 1, 1, 8, 0),
                LocalDateTime.of(2027, 1, 1, 16, 0)
        );

        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));
    }

    @Test
    void isCarerEligibleForBooking_RejectsInactiveAndSuspendedCarers() {
        EligibilityRulesEngine.CarerProjection carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), ORG_A, "Test", "Carer", "carer@example.test", "000", "RN",
                List.of("BLS"), "London", "CITIZEN", 50
        );
        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null, LocalDateTime.of(2027, 1, 1, 8, 0),
                LocalDateTime.of(2027, 1, 1, 16, 0)
        );

        assertTrue(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));

        carer.setStatus("INACTIVE");
        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));

        carer.setStatus("SUSPENDED");
        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));

        carer.setStatus("ACTIVE");
        assertTrue(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));

        // Explicit null status must fail closed (cannot bypass the ACTIVE gate)
        carer.setStatus(null);
        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));
    }

    @Test
    void isCarerEligibleForBooking_DistinguishesLegacyMissingStatusFromExplicitNullJson() {
        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), ORG_A, UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null, LocalDateTime.of(2027, 1, 1, 8, 0),
                LocalDateTime.of(2027, 1, 1, 16, 0)
        );
        JsonMapper mapper = JsonMapper.builder().build();
        UUID carerId = UUID.randomUUID();

        // Legacy cached JSON without status field retains default "ACTIVE" initializer
        String legacyJson = """
                {
                  "carerId": "%s",
                  "organisationId": "%s",
                  "firstName": "Test",
                  "lastName": "Carer",
                  "email": "carer@example.test",
                  "phone": "000",
                  "grade": "RN",
                  "qualifications": ["BLS"],
                  "location": "London",
                  "visaStatus": "CITIZEN",
                  "maxTravelDistance": 50
                }
                """.formatted(carerId, ORG_A);
        EligibilityRulesEngine.CarerProjection legacyCarer =
                mapper.readValue(legacyJson, EligibilityRulesEngine.CarerProjection.class);
        assertEquals("ACTIVE", legacyCarer.getStatus());
        assertTrue(eligibilityRulesEngine.isCarerEligibleForBooking(legacyCarer, booking));

        // Explicit null status in JSON overrides the initializer and is rejected
        String explicitNullJson = """
                {
                  "carerId": "%s",
                  "organisationId": "%s",
                  "firstName": "Test",
                  "lastName": "Carer",
                  "email": "carer@example.test",
                  "phone": "000",
                  "grade": "RN",
                  "qualifications": ["BLS"],
                  "location": "London",
                  "visaStatus": "CITIZEN",
                  "maxTravelDistance": 50,
                  "status": null
                }
                """.formatted(carerId, ORG_A);
        EligibilityRulesEngine.CarerProjection nullStatusCarer =
                mapper.readValue(explicitNullJson, EligibilityRulesEngine.CarerProjection.class);
        assertNull(nullStatusCarer.getStatus());
        assertFalse(eligibilityRulesEngine.isCarerEligibleForBooking(nullStatusCarer, booking));
    }
}
