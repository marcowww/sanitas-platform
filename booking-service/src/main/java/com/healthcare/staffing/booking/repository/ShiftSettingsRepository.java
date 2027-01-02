package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.ShiftSettings;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface ShiftSettingsRepository extends JpaRepository<ShiftSettings, ShiftSettings.Key> {

    @Query("SELECT s FROM ShiftSettings s WHERE s.organisationId = :organisationId AND s.scopeId = :scopeId")
    Optional<ShiftSettings> find(@Param("organisationId") UUID organisationId, @Param("scopeId") UUID scopeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM ShiftSettings s WHERE s.organisationId = :organisationId AND s.scopeId = :scopeId")
    Optional<ShiftSettings> findForUpdate(@Param("organisationId") UUID organisationId, @Param("scopeId") UUID scopeId);
}
