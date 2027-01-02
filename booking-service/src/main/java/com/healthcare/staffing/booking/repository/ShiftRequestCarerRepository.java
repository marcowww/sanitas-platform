package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.ShiftRequestCarer;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ShiftRequestCarerRepository extends Repository<ShiftRequestCarer, UUID> {

    @Modifying
    @Query(value = "INSERT INTO shift_request_carers (carer_id) VALUES (:carerId) ON CONFLICT DO NOTHING",
            nativeQuery = true)
    void insertIfMissing(@Param("carerId") UUID carerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ShiftRequestCarer c WHERE c.carerId = :carerId")
    Optional<ShiftRequestCarer> lock(@Param("carerId") UUID carerId);
}
