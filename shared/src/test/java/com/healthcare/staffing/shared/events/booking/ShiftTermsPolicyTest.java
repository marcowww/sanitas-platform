package com.healthcare.staffing.shared.events.booking;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShiftTermsPolicyTest {

    @Test
    void nonMaterialEditsNotesAndHigherOrEqualPayDoNotCountAsChangedTerms() {
        assertFalse(ShiftTermsPolicy.isAlwaysMaterialChange(null));
        assertFalse(ShiftTermsPolicy.isMaterialChange(null, new BigDecimal("35.00")));
        assertFalse(ShiftTermsPolicy.isMaterialChange(new BookingChanges(), new BigDecimal("35.00")));

        BookingChanges notesOnly = new BookingChanges();
        notesOnly.setSpecialRequirements("Updated ward entry code");
        assertFalse(ShiftTermsPolicy.isAlwaysMaterialChange(notesOnly));
        assertFalse(ShiftTermsPolicy.isMaterialChange(notesOnly, new BigDecimal("35.00")));

        BookingChanges higherPay = new BookingChanges();
        higherPay.setHourlyRate(new BigDecimal("38.00"));
        assertFalse(ShiftTermsPolicy.isAlwaysMaterialChange(higherPay));
        assertFalse(ShiftTermsPolicy.isRateLowered(higherPay, new BigDecimal("35.00")));
        assertFalse(ShiftTermsPolicy.isMaterialChange(higherPay, new BigDecimal("35.00")));

        BookingChanges equalPay = new BookingChanges();
        equalPay.setHourlyRate(new BigDecimal("35.00"));
        assertFalse(ShiftTermsPolicy.isRateLowered(equalPay, new BigDecimal("35.00")));
        assertFalse(ShiftTermsPolicy.isMaterialChange(equalPay, new BigDecimal("35.00")));
    }

    @Test
    void lowerPayAndAnyCoreShiftTermChangeCountAsMaterial() {
        BookingChanges lowerPay = new BookingChanges();
        lowerPay.setHourlyRate(new BigDecimal("34.99"));
        assertFalse(ShiftTermsPolicy.isAlwaysMaterialChange(lowerPay));
        assertTrue(ShiftTermsPolicy.isRateLowered(lowerPay, new BigDecimal("35.00")));
        assertTrue(ShiftTermsPolicy.isMaterialChange(lowerPay, new BigDecimal("35.00")));
        assertFalse(ShiftTermsPolicy.isMaterialChange(lowerPay, null));

        BookingChanges startTime = new BookingChanges();
        startTime.setStartTime(Instant.parse("2027-05-01T09:00:00Z"));
        assertTrue(ShiftTermsPolicy.isMaterialChange(startTime, new BigDecimal("35.00")));

        BookingChanges endTime = new BookingChanges();
        endTime.setEndTime(Instant.parse("2027-05-01T17:00:00Z"));
        assertTrue(ShiftTermsPolicy.isMaterialChange(endTime, new BigDecimal("35.00")));

        BookingChanges location = new BookingChanges();
        location.setLocation("Manchester");
        assertTrue(ShiftTermsPolicy.isMaterialChange(location, new BigDecimal("35.00")));

        BookingChanges latitude = new BookingChanges();
        latitude.setLatitude(51.51);
        assertTrue(ShiftTermsPolicy.isMaterialChange(latitude, new BigDecimal("35.00")));

        BookingChanges longitude = new BookingChanges();
        longitude.setLongitude(-0.12);
        assertTrue(ShiftTermsPolicy.isMaterialChange(longitude, new BigDecimal("35.00")));

        BookingChanges grade = new BookingChanges();
        grade.setGrade("SENIOR_RN");
        assertTrue(ShiftTermsPolicy.isMaterialChange(grade, new BigDecimal("35.00")));

        BookingChanges qualifications = new BookingChanges();
        qualifications.setRequiredQualifications(List.of("BLS", "ALS"));
        assertTrue(ShiftTermsPolicy.isMaterialChange(qualifications, new BigDecimal("35.00")));

        BookingChanges shiftType = new BookingChanges();
        shiftType.setShift("NIGHT");
        assertTrue(ShiftTermsPolicy.isMaterialChange(shiftType, new BigDecimal("35.00")));
    }
}
