package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.BookingIdempotencyRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface BookingIdempotencyRecordRepository extends JpaRepository<BookingIdempotencyRecord, String> {
}
