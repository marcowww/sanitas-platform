package com.healthcare.staffing.invitation.repository;

import com.healthcare.staffing.invitation.domain.Invitation;
import com.healthcare.staffing.invitation.domain.InvitationStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface InvitationRepository extends JpaRepository<Invitation, UUID> {

    boolean existsByBookingIdAndCarerIdAndStatus(UUID bookingId, UUID carerId, InvitationStatus status);

    long countByBookingIdAndStatus(UUID bookingId, InvitationStatus status);

    Page<Invitation> findByCarerIdAndOrganisationId(UUID carerId, UUID organisationId, Pageable pageable);

    Page<Invitation> findByCarerIdAndOrganisationIdAndStatus(
            UUID carerId, UUID organisationId, InvitationStatus status, Pageable pageable);

    Page<Invitation> findByCarerIdAndOrganisationIdAndFacilityIdIn(
            UUID carerId, UUID organisationId, Collection<UUID> facilityIds, Pageable pageable);

    Page<Invitation> findByCarerIdAndOrganisationIdAndFacilityIdInAndStatus(
            UUID carerId, UUID organisationId, Collection<UUID> facilityIds, InvitationStatus status, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationId(UUID bookingId, UUID organisationId, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationIdAndStatus(
            UUID bookingId, UUID organisationId, InvitationStatus status, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationIdAndFacilityIdIn(
            UUID bookingId, UUID organisationId, Collection<UUID> facilityIds, Pageable pageable);

    Page<Invitation> findByBookingIdAndOrganisationIdAndFacilityIdInAndStatus(
            UUID bookingId, UUID organisationId, Collection<UUID> facilityIds, InvitationStatus status, Pageable pageable);

    List<Invitation> findByBookingIdAndStatus(UUID bookingId, InvitationStatus status);

    List<Invitation> findByStatusAndExpiresAtLessThanEqual(InvitationStatus status, Instant cutoff);
}
