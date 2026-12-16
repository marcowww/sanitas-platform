package com.healthcare.staffing.viewmaintenance.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
class EligibilityRulesEngineTest {

    private EligibilityRulesEngine eligibilityRulesEngine;

    @BeforeEach
    void setUp() {
        eligibilityRulesEngine = new EligibilityRulesEngine();
    }

    @Test
    void isCarerEligibleForBooking_SameGradeAndQualifications_ShouldReturnTrue() {
        // Arrange
        EligibilityRulesEngine.CarerProjection carer = new EligibilityRulesEngine.CarerProjection(
                UUID.randomUUID(), "Test", "Carer", "carer@example.test", "000", "RN",
                List.of("BLS", "ACLS"), "London", "CITIZEN", 50
        );

        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
                List.of("BLS"), "London", null,
                LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(1).plusHours(8)
        );

        // Act
        boolean result = eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking);

        // Assert
        assertTrue(result);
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
                UUID.randomUUID(), "Test", "Carer", "carer@example.test", "000", "RN",
                null, "London", "CITIZEN", 50
        );
        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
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
                UUID.randomUUID(), "Test", "Carer", "carer@example.test", "000", "RN",
                List.of("BLS"), "London", "CITIZEN", 50
        );
        EligibilityRulesEngine.BookingProjection booking = new EligibilityRulesEngine.BookingProjection(
                UUID.randomUUID(), UUID.randomUUID(), "Day", "RN", BigDecimal.TEN,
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

        // Legacy cached projections without status remain eligible until refreshed
        carer.setStatus(null);
        assertTrue(eligibilityRulesEngine.isCarerEligibleForBooking(carer, booking));
    }
}
