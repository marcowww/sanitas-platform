package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.Booking;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface BookingRepository extends JpaRepository<Booking, UUID>, JpaSpecificationExecutor<Booking> {

    Page<Booking> findByOrganisationId(UUID organisationId, Pageable pageable);

    Page<Booking> findByOrganisationIdAndFacilityIdIn(
            UUID organisationId, Collection<UUID> facilityIds, Pageable pageable);

    @Query("SELECT b FROM Booking b WHERE b.organisationId = :organisationId "
            + "AND (b.status = :openStatus OR b.assignedCarerId = :carerId)")
    Page<Booking> findVisibleForCarer(
            @Param("organisationId") UUID organisationId,
            @Param("openStatus") Booking.BookingStatus openStatus,
            @Param("carerId") UUID carerId,
            Pageable pageable);

    List<Booking> findByFacilityIdAndStatus(UUID facilityId, Booking.BookingStatus status);

    @Query("SELECT b FROM Booking b WHERE b.startTime >= :startDate AND b.endTime <= :endDate")
    List<Booking> findByDateRange(@Param("startDate") Instant startDate,
                                 @Param("endDate") Instant endDate);

    List<Booking> findByAssignedCarerId(UUID carerId);

    @Query("SELECT b FROM Booking b WHERE b.status = :status AND b.startTime >= :fromDate")
    List<Booking> findByStatusAndStartTimeAfter(@Param("status") Booking.BookingStatus status,
                                              @Param("fromDate") Instant fromDate);
}
