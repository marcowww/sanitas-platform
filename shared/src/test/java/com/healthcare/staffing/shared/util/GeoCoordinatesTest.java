package com.healthcare.staffing.shared.util;

import com.healthcare.staffing.shared.dto.PageResponse;
import com.healthcare.staffing.shared.error.DomainValidationException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GeoCoordinatesTest {

    @Test
    void validatesOptionalCoordinatePairs() {
        assertDoesNotThrow(() -> GeoCoordinates.validateOptionalPair(null, null));
        assertDoesNotThrow(() -> GeoCoordinates.validateOptionalPair(51.5074, -0.1278));
        assertDoesNotThrow(() -> GeoCoordinates.validateOptionalPair(-90.0, 180.0));

        assertThrows(DomainValidationException.class, () -> GeoCoordinates.validateOptionalPair(51.5, null));
        assertThrows(DomainValidationException.class, () -> GeoCoordinates.validateOptionalPair(null, -0.12));
        assertThrows(DomainValidationException.class, () -> GeoCoordinates.validateOptionalPair(90.1, 0.0));
        assertThrows(DomainValidationException.class, () -> GeoCoordinates.validateOptionalPair(-90.1, 0.0));
        assertThrows(DomainValidationException.class, () -> GeoCoordinates.validateOptionalPair(0.0, 180.1));
        assertThrows(DomainValidationException.class, () -> GeoCoordinates.validateOptionalPair(0.0, -180.1));
        assertThrows(DomainValidationException.class, () -> GeoCoordinates.validateOptionalPair(Double.NaN, 0.0));
        assertThrows(DomainValidationException.class, () -> GeoCoordinates.validateOptionalPair(0.0, Double.POSITIVE_INFINITY));
    }

    @Test
    void roundsCoordinatesToTwoDecimalPlacesForEventPrivacy() {
        assertNull(GeoCoordinates.roundCoarse(null));
        assertEquals(51.51, GeoCoordinates.roundCoarse(51.5074));
        assertEquals(-0.13, GeoCoordinates.roundCoarse(-0.1278));
        assertEquals(0.0, GeoCoordinates.roundCoarse(0.004));
    }

    @Test
    void computesAccurateBirdsFlightHaversineMiles() {
        // Same point -> 0.0 miles
        assertEquals(0.0, GeoCoordinates.haversineMiles(51.5074, -0.1278, 51.5074, -0.1278));

        // Central London to Watford (~15-16 miles)
        double londonToWatford = GeoCoordinates.haversineMiles(51.5074, -0.1278, 51.6565, -0.3903);
        assertTrue(londonToWatford > 14.0 && londonToWatford < 17.0, "Expected ~15.3 miles, got " + londonToWatford);

        // Central London to Oxford (~51-52 miles, outside 50-mile UK catchment)
        double londonToOxford = GeoCoordinates.haversineMiles(51.5074, -0.1278, 51.7520, -1.2577);
        assertTrue(londonToOxford > 50.0 && londonToOxford < 53.0, "Expected ~51.3 miles, got " + londonToOxford);
    }

    @Test
    void pageResponseSliceHandlesEmptyPartialAndOutOfRangePages() {
        PageResponse<String> empty = PageResponse.slice(List.of(), 0, 20);
        assertEquals(List.of(), empty.content());
        assertEquals(0, empty.totalElements());
        assertEquals(0, empty.totalPages());
        assertTrue(empty.first());
        assertTrue(empty.last());

        List<String> items = List.of("a", "b", "c", "d", "e");
        PageResponse<String> page0 = PageResponse.slice(items, 0, 2);
        assertEquals(List.of("a", "b"), page0.content());
        assertEquals(5, page0.totalElements());
        assertEquals(3, page0.totalPages());
        assertTrue(page0.first());
        assertFalse(page0.last());

        PageResponse<String> page2 = PageResponse.slice(items, 2, 2);
        assertEquals(List.of("e"), page2.content());
        assertFalse(page2.first());
        assertTrue(page2.last());

        PageResponse<String> beyondLast = PageResponse.slice(items, 5, 2);
        assertEquals(List.of(), beyondLast.content());
        assertTrue(beyondLast.last());

        assertThrows(DomainValidationException.class, () -> PageResponse.slice(items, -1, 2));
        assertThrows(DomainValidationException.class, () -> PageResponse.slice(items, 0, 0));
        assertThrows(DomainValidationException.class, () -> PageResponse.slice(items, 0, 101));
    }
}
