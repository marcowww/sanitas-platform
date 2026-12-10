package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.Booking;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:booking_test_db;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class BookingRepositoryJpaTest {

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private TestEntityManager entityManager;

    @Test
    void persistsAndReloadsBookingFromDatabaseUnderHibernate7AndSpringBoot4() {
        UUID facilityId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.of(2027, 3, 1, 8, 0);
        LocalDateTime end = LocalDateTime.of(2027, 3, 1, 20, 0);

        Booking booking = new Booking(
                facilityId, "DAY", start, end, "RN",
                new BigDecimal("42.50"), "London", "Synthetic ICU", List.of("BLS", "ACLS"));

        Booking saved = bookingRepository.saveAndFlush(booking);
        entityManager.clear();

        Booking reloaded = bookingRepository.findById(saved.getId()).orElseThrow();

        assertEquals(facilityId, reloaded.getFacilityId());
        assertEquals(new BigDecimal("42.50"), reloaded.getHourlyRate());
        assertEquals(Booking.BookingStatus.OPEN, reloaded.getStatus());
        assertEquals(List.of("BLS", "ACLS"), reloaded.getRequiredQualifications());
    }
}
