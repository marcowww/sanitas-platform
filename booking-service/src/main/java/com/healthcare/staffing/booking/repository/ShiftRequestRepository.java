package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.ShiftRequest;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ShiftRequestRepository
        extends JpaRepository<ShiftRequest, UUID>, JpaSpecificationExecutor<ShiftRequest> {

    /** Reads only the ID, so that the request itself is first loaded after its shift is locked. */
    @Query("SELECT r.bookingId FROM ShiftRequest r WHERE r.id = :id")
    Optional<UUID> findBookingId(@Param("id") UUID id);

    Optional<ShiftRequest> findByIdempotencyKey(String idempotencyKey);

    List<ShiftRequest> findAllByBookingIdAndCarerId(UUID bookingId, UUID carerId);

    @Query("""
            SELECT r FROM ShiftRequest r
            WHERE r.bookingId = :bookingId AND r.state IN (WAITING, CHOSEN)
            ORDER BY r.createdAt, r.id""")
    List<ShiftRequest> findActive(@Param("bookingId") UUID bookingId);

    @Query("""
            SELECT COUNT(r) FROM ShiftRequest r
            WHERE r.carerId = :carerId
              AND (r.state = CHOSEN OR (r.state = WAITING AND r.deadline > :now))""")
    long countWaiting(@Param("carerId") UUID carerId, @Param("now") Instant now);

    /** True while carer-service may still hold, or still get, a time block of an earlier request. */
    @Query("""
            SELECT COUNT(r) > 0 FROM ShiftRequest r
            WHERE r.bookingId = :bookingId AND r.carerId = :carerId
              AND r.state <> ACCEPTED AND r.timeState IN (RESERVING, RESERVED, RELEASING)""")
    boolean isTimeNotReleased(@Param("bookingId") UUID bookingId, @Param("carerId") UUID carerId);

    @Query("""
            SELECT COUNT(r) > 0 FROM ShiftRequest r
            WHERE r.bookingId = :bookingId AND r.carerId = :carerId
              AND r.state = DECLINED AND r.declinedToInvite = false AND r.endedTermsVersion = :termsVersion""")
    boolean isDeclinedOnTheseTerms(
            @Param("bookingId") UUID bookingId, @Param("carerId") UUID carerId, @Param("termsVersion") long termsVersion);

    @Query("""
            SELECT DISTINCT r.bookingId FROM ShiftRequest r
            WHERE r.state = WAITING AND r.deadline <= :now
            ORDER BY r.bookingId""")
    List<UUID> findBookingIdsWithOverdueRequests(@Param("now") Instant now, Limit limit);

    /** Time blocks to release, and requests that were interrupted while their block was being made. */
    @Query(value = """
            SELECT r FROM ShiftRequest r
            WHERE (r.timeState = RELEASING AND r.releaseNotBefore <= :now)
               OR (r.timeState = RESERVING AND r.reservingSince <= :stuckSince)
            ORDER BY r.createdAt, r.id""",
            countQuery = """
            SELECT COUNT(r) FROM ShiftRequest r
            WHERE (r.timeState = RELEASING AND r.releaseNotBefore <= :now)
               OR (r.timeState = RESERVING AND r.reservingSince <= :stuckSince)""")
    Page<ShiftRequest> findUnfinished(
            @Param("now") Instant now, @Param("stuckSince") Instant stuckSince, Pageable pageable);
}
