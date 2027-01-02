package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.Booking;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BookingRepository extends JpaRepository<Booking, UUID>, JpaSpecificationExecutor<Booking> {

    List<Booking> findByFacilityIdAndStatus(UUID facilityId, Booking.BookingStatus status);

    @Query("SELECT b FROM Booking b WHERE b.startTime >= :startDate AND b.endTime <= :endDate")
    List<Booking> findByDateRange(@Param("startDate") Instant startDate,
                                 @Param("endDate") Instant endDate);

    List<Booking> findByAssignedCarerId(UUID carerId);

    @Query("SELECT b FROM Booking b WHERE b.status = :status AND b.startTime >= :fromDate")
    List<Booking> findByStatusAndStartTimeAfter(@Param("status") Booking.BookingStatus status,
                                              @Param("fromDate") Instant fromDate);

    /** Every command that can change who may have the shift starts here. See ShiftGate. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    Optional<Booking> findByIdForUpdate(@Param("id") UUID id);

    record OpenMark(boolean openToCarers, long version) {
    }

    @Query("""
            SELECT new com.healthcare.staffing.booking.repository.BookingRepository$OpenMark(b.openToCarers, b.version)
            FROM Booking b WHERE b.id = :id AND b.openMarkUnsent = true""")
    Optional<OpenMark> findUnsentOpenMark(@Param("id") UUID id);

    /** Doesn't raise the version: nothing about the shift changes. */
    @Transactional
    @Modifying
    @Query("UPDATE Booking b SET b.openMarkUnsent = false WHERE b.id = :id AND b.version = :version")
    int markOpenMarkSent(@Param("id") UUID id, @Param("version") long version);

    @Query("SELECT b.id FROM Booking b WHERE b.openMarkUnsent = true ORDER BY b.id")
    List<UUID> findIdsWithUnsentOpenMark(Limit limit);

    /** Open shifts whose mark no longer fits, for example because an invitation's lock ran out. */
    @Query("""
            SELECT b.id FROM Booking b
            WHERE b.status = com.healthcare.staffing.booking.domain.Booking$BookingStatus.OPEN
              AND b.openToCarers = (CASE WHEN EXISTS (
                    SELECT 1 FROM InvitationLock l
                    WHERE l.bookingId = b.id AND l.releasedAt IS NULL AND l.expiresAt > :now)
                  THEN true ELSE false END)
            ORDER BY b.id""")
    List<UUID> findIdsWithWrongOpenMark(@Param("now") Instant now, Limit limit);
}
