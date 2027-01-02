package com.healthcare.staffing.invitation.repository;

import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface InvitationRepository extends JpaRepository<Invitation, UUID> {

    boolean existsByBookingIdAndCarerIdAndStatus(UUID bookingId, UUID carerId, InvitationStatus status);

    boolean existsByBookingIdAndCarerIdAndStatusIn(
            UUID bookingId, UUID carerId, Collection<InvitationStatus> statuses);

    long countByBookingIdAndStatus(UUID bookingId, InvitationStatus status);

    long countByBookingIdAndStatusIn(UUID bookingId, Collection<InvitationStatus> statuses);

    Page<Invitation> findByCarerIdAndOrganisationId(UUID carerId, UUID organisationId, Pageable pageable);

    Page<Invitation> findByCarerIdAndOrganisationIdAndStatus(
            UUID carerId, UUID organisationId, InvitationStatus status, Pageable pageable);

    Page<Invitation> findByCarerIdAndOrganisationIdAndStatusIn(
            UUID carerId, UUID organisationId, Collection<InvitationStatus> statuses, Pageable pageable);

    Page<Invitation> findByCarerIdAndOrganisationIdAndFacilityIdIn(
            UUID carerId, UUID organisationId, Collection<UUID> facilityIds, Pageable pageable);

    Page<Invitation> findByCarerIdAndOrganisationIdAndFacilityIdInAndStatus(
            UUID carerId, UUID organisationId, Collection<UUID> facilityIds, InvitationStatus status, Pageable pageable);

    Page<Invitation> findByCarerIdAndOrganisationIdAndFacilityIdInAndStatusIn(
            UUID carerId, UUID organisationId, Collection<UUID> facilityIds,
            Collection<InvitationStatus> statuses, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationId(UUID bookingId, UUID organisationId, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationIdAndStatus(
            UUID bookingId, UUID organisationId, InvitationStatus status, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationIdAndStatusIn(
            UUID bookingId, UUID organisationId, Collection<InvitationStatus> statuses, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationIdAndFacilityIdIn(
            UUID bookingId, UUID organisationId, Collection<UUID> facilityIds, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationIdAndFacilityIdInAndStatus(
            UUID bookingId, UUID organisationId, Collection<UUID> facilityIds, InvitationStatus status, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationIdAndFacilityIdInAndStatusIn(
            UUID bookingId, UUID organisationId, Collection<UUID> facilityIds,
            Collection<InvitationStatus> statuses, Pageable pageable);

    List<Invitation> findByBookingIdAndStatus(UUID bookingId, InvitationStatus status);

    List<Invitation> findByBookingIdAndStatusIn(UUID bookingId, Collection<InvitationStatus> statuses);

    List<Invitation> findByStatusAndExpiresAtLessThanEqual(InvitationStatus status, Instant cutoff);

    List<Invitation> findByStatusAndCreatedAtLessThanEqual(
            InvitationStatus status, Instant cutoff, Pageable pageable);

    @Query("""
            SELECT i FROM Invitation i
            WHERE i.lockReleasePending = true
               OR (i.lockSynced = true AND i.status NOT IN :activeStatuses)
            ORDER BY i.updatedAt ASC, i.id ASC
            """)
    List<Invitation> findInvitationsNeedingLockRelease(
            @Param("activeStatuses") Collection<InvitationStatus> activeStatuses,
            Pageable pageable);

    List<Invitation> findByStatusAndLockSyncedFalseAndExpiresAtAfter(
            InvitationStatus status, Instant now, Pageable pageable);
}
