package com.healthcare.staffing.booking.repository;

import com.healthcare.staffing.booking.domain.InvitationLock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.UUID;

@Repository
public interface InvitationLockRepository extends JpaRepository<InvitationLock, UUID> {

    @Query("""
            SELECT COUNT(l) > 0 FROM InvitationLock l
            WHERE l.bookingId = :bookingId AND l.releasedAt IS NULL AND l.expiresAt > :now""")
    boolean isInvitedTo(@Param("bookingId") UUID bookingId, @Param("now") Instant now);

    @Query("""
            SELECT COUNT(l) > 0 FROM InvitationLock l
            WHERE l.bookingId = :bookingId AND l.carerId = :carerId
              AND l.releasedAt IS NULL AND l.expiresAt > :now""")
    boolean isInvited(@Param("bookingId") UUID bookingId, @Param("carerId") UUID carerId, @Param("now") Instant now);
}
