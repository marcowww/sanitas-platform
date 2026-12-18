package com.healthcare.staffing.carer.repository;

import com.healthcare.staffing.carer.domain.CarerIdempotencyRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface CarerIdempotencyRecordRepository extends JpaRepository<CarerIdempotencyRecord, String> {
}
