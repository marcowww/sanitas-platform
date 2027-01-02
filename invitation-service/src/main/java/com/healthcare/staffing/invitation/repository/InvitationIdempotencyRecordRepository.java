package com.healthcare.staffing.invitation.repository;

import com.healthcare.staffing.invitation.domain.InvitationIdempotencyRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface InvitationIdempotencyRecordRepository extends JpaRepository<InvitationIdempotencyRecord, String> {

    int deleteByInvitationId(UUID invitationId);
}
