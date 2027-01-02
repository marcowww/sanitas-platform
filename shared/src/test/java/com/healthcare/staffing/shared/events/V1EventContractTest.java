package com.healthcare.staffing.shared.events;

import com.healthcare.staffing.shared.dto.EligibleCarerDto;
import com.healthcare.staffing.shared.events.booking.*;
import com.healthcare.staffing.shared.events.carer.*;
import com.healthcare.staffing.shared.events.invitation.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class V1EventContractTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void bookingV1EventsPreserveSchemaVersionUtcInstantPrecisionAggregateVersionAndOmitRedundantEventType() {
        UUID bookingId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();

        BookingCreated created = new BookingCreated(
                bookingId, orgId, facilityId, "DAY",
                Instant.parse("2027-05-01T08:00:00Z"), Instant.parse("2027-05-01T16:00:00Z"),
                "RN", new BigDecimal("35.50"), "London", "ICU", List.of("BLS"), 0L, "admin-sub-1");
        Instant preciseInstant = Instant.parse("2027-05-01T08:00:00.123456789Z");
        created.setOccurredAt(preciseInstant);

        String createdJson = mapper.writeValueAsString(created);
        JsonNode createdTree = mapper.readTree(createdJson);
        assertEquals(1, createdTree.get("schemaVersion").asInt());
        assertEquals("2027-05-01T08:00:00.123456789Z", createdTree.get("occurredAt").asString());
        assertEquals(0L, createdTree.get("aggregateVersion").asLong());
        assertEquals("admin-sub-1", createdTree.get("actorId").asString());
        assertNull(createdTree.get("eventType"), "Redundant eventType field must be absent in v1");
        assertNull(createdTree.get("timestamp"), "Legacy LocalDateTime timestamp must be absent in v1");

        BookingCreated roundTrippedCreated = mapper.readValue(createdJson, BookingCreated.class);
        assertEquals(preciseInstant, roundTrippedCreated.getOccurredAt());
        assertEquals(1, roundTrippedCreated.getSchemaVersion());
        assertEquals(0L, roundTrippedCreated.getAggregateVersion());

        BookingChanges changes = new BookingChanges();
        changes.setHourlyRate(new BigDecimal("38.75"));
        changes.setStartTime(Instant.parse("2027-05-01T09:00:00Z"));
        BookingModified modified = new BookingModified(bookingId, changes, "Rate update", 1L, "admin-sub-1");
        String modifiedJson = mapper.writeValueAsString(modified);
        JsonNode modifiedTree = mapper.readTree(modifiedJson);
        assertNull(modifiedTree.get("changes").get("grade"), "Unchanged fields omitted from typed BookingChanges");
        BookingModified roundTrippedModified = mapper.readValue(modifiedJson, BookingModified.class);
        assertEquals(new BigDecimal("38.75"), roundTrippedModified.getChanges().getHourlyRate());
        assertEquals(Instant.parse("2027-05-01T09:00:00Z"), roundTrippedModified.getChanges().getStartTime());
        assertEquals(1L, roundTrippedModified.getAggregateVersion());

        BookingBooked booked = new BookingBooked(bookingId, carerId, 2L, "fm-sub-1");
        assertEquals(2L, mapper.readValue(mapper.writeValueAsString(booked), BookingBooked.class).getAggregateVersion());

        BookingPullout pullout = new BookingPullout(bookingId, carerId, "System rollback", 3L, "SYSTEM:reconciler");
        assertEquals("SYSTEM:reconciler",
                mapper.readValue(mapper.writeValueAsString(pullout), BookingPullout.class).getActorId());

        BookingCancelled cancelled = new BookingCancelled(bookingId, "Ward closed", carerId, 4L, "admin-sub-1");
        BookingCancelled rtCancelled = mapper.readValue(mapper.writeValueAsString(cancelled), BookingCancelled.class);
        assertEquals(carerId, rtCancelled.getPreviouslyAssignedCarerId());
        assertEquals(4L, rtCancelled.getAggregateVersion());

        BookingCompleted completed = new BookingCompleted(bookingId, carerId, 5L, "fm-sub-1");
        assertEquals(5L, mapper.readValue(mapper.writeValueAsString(completed), BookingCompleted.class).getAggregateVersion());

        BookingOpenToCarersChanged openChanged = new BookingOpenToCarersChanged(
                bookingId, false, 6L, "SYSTEM:booking-service");
        String openChangedJson = mapper.writeValueAsString(openChanged);
        JsonNode openChangedTree = mapper.readTree(openChangedJson);
        assertEquals(1, openChangedTree.get("schemaVersion").asInt());
        assertFalse(openChangedTree.get("openToCarers").asBoolean());
        assertEquals(6L, openChangedTree.get("aggregateVersion").asLong());
        assertNull(openChangedTree.get("carerId"), "BookingOpenToCarersChanged must not expose carerId");
        assertNull(openChangedTree.get("reason"), "BookingOpenToCarersChanged must not carry free text");
        BookingOpenToCarersChanged rtOpenChanged = mapper.readValue(openChangedJson, BookingOpenToCarersChanged.class);
        assertEquals(bookingId, rtOpenChanged.getBookingId());
        assertFalse(rtOpenChanged.isOpenToCarers());
        assertEquals(6L, rtOpenChanged.getAggregateVersion());

        BookingOpenToCarersChanged unversionedOpenChanged = mapper.readValue(
                "{\"bookingId\":\"" + bookingId + "\",\"openToCarers\":true}",
                BookingOpenToCarersChanged.class);
        assertEquals(0, unversionedOpenChanged.getSchemaVersion());
    }

    @Test
    void carerV1EventsAndEligibleCarerDtoExcludeEmailPhoneAndRawVisaStatus() {
        UUID carerId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();

        NewCarer created = new NewCarer(
                carerId, orgId, "Synthetic", "Nurse", "London", "RN", List.of("BLS"),
                WorkAuthorization.UNRESTRICTED, 40, "ACTIVE", 0L, "admin-sub-1");
        String createdJson = mapper.writeValueAsString(created);
        JsonNode createdTree = mapper.readTree(createdJson);
        assertEquals(1, createdTree.get("schemaVersion").asInt());
        assertEquals("UNRESTRICTED", createdTree.get("workAuthorization").asString());
        assertNull(createdTree.get("email"));
        assertNull(createdTree.get("phone"));
        assertNull(createdTree.get("visaStatus"));
        assertNull(createdTree.get("eventType"));

        CarerChanges changes = new CarerChanges();
        changes.setWorkAuthorization(WorkAuthorization.RESTRICTED);
        changes.setMaxTravelDistance(60);
        CarerUpdated updated = new CarerUpdated(carerId, changes, "Profile update", 1L, "admin-sub-1");
        String updatedJson = mapper.writeValueAsString(updated);
        JsonNode updatedTree = mapper.readTree(updatedJson);
        assertNull(updatedTree.get("changes").get("email"));
        assertNull(updatedTree.get("changes").get("phone"));
        assertNull(updatedTree.get("changes").get("visaStatus"));
        assertEquals(WorkAuthorization.RESTRICTED,
                mapper.readValue(updatedJson, CarerUpdated.class).getChanges().getWorkAuthorization());

        CarerDeleted deleted = new CarerDeleted(carerId, orgId, 2L, "admin-sub-1");
        String deletedJson = mapper.writeValueAsString(deleted);
        CarerDeleted rtDeleted = mapper.readValue(deletedJson, CarerDeleted.class);
        assertEquals(carerId, rtDeleted.getCarerId());
        assertEquals(orgId, rtDeleted.getOrganisationId());
        assertEquals(2L, rtDeleted.getAggregateVersion());
        assertEquals("admin-sub-1", rtDeleted.getActorId());

        EligibleCarerDto dto = new EligibleCarerDto(
                carerId, orgId, "Synthetic", "Nurse", "London", "RN", List.of("BLS"), 40, 5.0, true);
        JsonNode dtoTree = mapper.readTree(mapper.writeValueAsString(dto));
        assertNull(dtoTree.get("email"));
        assertNull(dtoTree.get("phone"));
        assertNull(dtoTree.get("visaStatus"));
    }

    @Test
    void unversionedPayloadDeserializesWithSchemaVersionZeroAndWorkAuthorizationMapsFailClosed() {
        BookingBooked unversioned = mapper.readValue(
                "{\"bookingId\":\"" + UUID.randomUUID() + "\",\"carerId\":\"" + UUID.randomUUID() + "\"}",
                BookingBooked.class);
        assertEquals(0, unversioned.getSchemaVersion());

        assertEquals(WorkAuthorization.UNRESTRICTED, WorkAuthorization.fromVisaStatus("CITIZEN"));
        assertEquals(WorkAuthorization.UNRESTRICTED, WorkAuthorization.fromVisaStatus("BRITISH_CITIZEN"));
        assertEquals(WorkAuthorization.UNRESTRICTED, WorkAuthorization.fromVisaStatus("PERMANENT_RESIDENT"));
        assertEquals(WorkAuthorization.UNRESTRICTED, WorkAuthorization.fromVisaStatus("SETTLED"));
        assertEquals(WorkAuthorization.RESTRICTED, WorkAuthorization.fromVisaStatus("WORK_VISA"));
        assertEquals(WorkAuthorization.NONE, WorkAuthorization.fromVisaStatus("VISA_REQUIRED"));
        assertEquals(WorkAuthorization.NONE, WorkAuthorization.fromVisaStatus(null));
        assertEquals(WorkAuthorization.NONE, WorkAuthorization.fromVisaStatus("  "));
        assertEquals(WorkAuthorization.NONE, WorkAuthorization.fromVisaStatus("TOURIST"));
    }

    @Test
    void invitationV1EventsPreserveSchemaVersionUtcInstantsRedactedToStringAndFailClosedWhenUnversioned() {
        UUID invitationId = UUID.randomUUID();
        UUID bookingId = UUID.randomUUID();
        UUID carerId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        UUID facilityId = UUID.randomUUID();
        Instant expiresAt = Instant.parse("2027-05-01T08:00:00Z");
        Instant actionAt = Instant.parse("2027-04-30T10:15:30.123456Z");

        InvitationCreated created = new InvitationCreated(
                invitationId, bookingId, carerId, orgId, facilityId,
                expiresAt, List.of("EXCEEDS_CARER_TRAVEL_RADIUS"), 0L, "fm-sub-1");
        String createdJson = mapper.writeValueAsString(created);
        JsonNode createdTree = mapper.readTree(createdJson);
        assertEquals(1, createdTree.get("schemaVersion").asInt());
        assertEquals(expiresAt.toString(), createdTree.get("expiresAt").asString());
        assertEquals("EXCEEDS_CARER_TRAVEL_RADIUS", createdTree.get("softExclusionReasons").get(0).asString());
        assertNull(createdTree.get("message"), "Free-text message must not be replicated in InvitationCreated");
        InvitationCreated rtCreated = mapper.readValue(createdJson, InvitationCreated.class);
        assertEquals(invitationId, rtCreated.getInvitationId());
        assertEquals(expiresAt, rtCreated.getExpiresAt());
        assertEquals(List.of("EXCEEDS_CARER_TRAVEL_RADIUS"), rtCreated.getSoftExclusionReasons());

        InvitationAccepted accepted = new InvitationAccepted(
                invitationId, bookingId, carerId, orgId, facilityId, actionAt, 1L, "carer-sub-1");
        assertEquals(actionAt, mapper.readValue(mapper.writeValueAsString(accepted), InvitationAccepted.class).getRespondedAt());

        InvitationDeclined declined = new InvitationDeclined(
                invitationId, bookingId, carerId, orgId, facilityId, actionAt, 1L, "carer-sub-1");
        String declinedJson = mapper.writeValueAsString(declined);
        JsonNode declinedTree = mapper.readTree(declinedJson);
        assertNull(declinedTree.get("declineReason"), "Free-text declineReason must not be replicated in InvitationDeclined");
        assertEquals(actionAt, mapper.readValue(declinedJson, InvitationDeclined.class).getRespondedAt());

        InvitationExpired expired = new InvitationExpired(
                invitationId, bookingId, carerId, orgId, facilityId, actionAt, 1L, "SYSTEM:invitation-service");
        assertEquals("SYSTEM:invitation-service",
                mapper.readValue(mapper.writeValueAsString(expired), InvitationExpired.class).getActorId());

        InvitationWithdrawn withdrawn = new InvitationWithdrawn(
                invitationId, bookingId, carerId, orgId, facilityId, actionAt,
                InvitationWithdrawalReason.SHIFT_TERMS_MODIFIED, 1L, "fm-sub-1");
        String withdrawnJson = mapper.writeValueAsString(withdrawn);
        JsonNode withdrawnTree = mapper.readTree(withdrawnJson);
        assertNull(withdrawnTree.get("reason"), "Free-text reason must not appear on InvitationWithdrawn");
        assertEquals("SHIFT_TERMS_MODIFIED", withdrawnTree.get("reasonCode").asString());
        assertEquals(InvitationWithdrawalReason.SHIFT_TERMS_MODIFIED,
                mapper.readValue(withdrawnJson, InvitationWithdrawn.class).getReasonCode());

        InvitationSuperseded superseded = new InvitationSuperseded(
                invitationId, bookingId, carerId, orgId, facilityId, actionAt,
                InvitationSupersedeReason.SHIFT_BOOKED, 1L, "SYSTEM:invitation-service");
        String supersededJson = mapper.writeValueAsString(superseded);
        JsonNode supersededTree = mapper.readTree(supersededJson);
        assertNull(supersededTree.get("winningCarerId"));
        assertNull(supersededTree.get("reason"));
        assertEquals("SHIFT_BOOKED", supersededTree.get("reasonCode").asString());
        InvitationSuperseded rtSuperseded = mapper.readValue(supersededJson, InvitationSuperseded.class);
        assertEquals(actionAt, rtSuperseded.getSupersededAt());
        assertEquals(InvitationSupersedeReason.SHIFT_BOOKED, rtSuperseded.getReasonCode());

        InvitationAccepted unversioned = mapper.readValue(
                "{\"invitationId\":\"" + invitationId + "\",\"bookingId\":\"" + bookingId + "\"}",
                InvitationAccepted.class);
        assertEquals(0, unversioned.getSchemaVersion());
    }
}
