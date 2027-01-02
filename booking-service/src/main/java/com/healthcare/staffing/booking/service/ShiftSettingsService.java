package com.healthcare.staffing.booking.service;

import com.healthcare.staffing.booking.domain.ShiftSettings;
import com.healthcare.staffing.booking.dto.EffectiveShiftSettings;
import com.healthcare.staffing.booking.dto.ShiftSettingsResponse;
import com.healthcare.staffing.booking.dto.UpdateShiftSettingsRequest;
import com.healthcare.staffing.booking.repository.ShiftSettingsRepository;
import com.healthcare.staffing.shared.error.DomainConflictException;
import com.healthcare.staffing.shared.error.DomainForbiddenException;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/** Settings apply to new requests only: a request keeps the deadline it was made with (A-08). */
@Service
@Transactional
public class ShiftSettingsService {

    private final ShiftSettingsRepository repository;
    private final Clock clock;

    public ShiftSettingsService(ShiftSettingsRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public EffectiveShiftSettings effective(UUID organisationId, UUID facilityId) {
        EffectiveShiftSettings defaults = defaults(organisationId);
        return repository.find(organisationId, facilityId).map(defaults::with).orElse(defaults);
    }

    private EffectiveShiftSettings defaults(UUID organisationId) {
        return repository.find(organisationId, organisationId)
                .map(EffectiveShiftSettings.DEFAULTS::with)
                .orElse(EffectiveShiftSettings.DEFAULTS);
    }

    /** @param facilityId the care home, or null for the organisation's defaults */
    @Transactional(readOnly = true)
    public ShiftSettingsResponse get(SanitasPrincipal principal, UUID facilityId) {
        UUID organisationId = principal.requireOrgId();
        if (facilityId == null) {
            principal.requireCanManageOrganisation(organisationId);
        } else {
            requireCareHome(organisationId, facilityId);
            principal.requireCanManageFacility(organisationId, facilityId);
        }
        ShiftSettings level = repository.find(organisationId, scope(organisationId, facilityId)).orElse(null);
        return ShiftSettingsResponse.of(organisationId, facilityId, level, inherited(organisationId, facilityId));
    }

    public ShiftSettingsResponse update(SanitasPrincipal principal, UUID facilityId, UpdateShiftSettingsRequest update) {
        UUID organisationId = principal.requireOrgId();
        if (facilityId == null) {
            if (!principal.isOrgAdmin()) {
                throw new DomainForbiddenException("Only administrators can change the organisation's defaults");
            }
        } else {
            requireCareHome(organisationId, facilityId);
            principal.requireCanManageFacility(organisationId, facilityId);
            if (update.getMaxWaitingPerCarer() != null) {
                throw new DomainValidationException("maxWaitingPerCarer can only be set for the organisation");
            }
        }

        UUID scopeId = scope(organisationId, facilityId);
        ShiftSettings level = repository.findForUpdate(organisationId, scopeId).orElse(null);
        if (!Objects.equals(level == null ? null : level.getVersion(), update.getVersion())) {
            throw new DomainConflictException("Someone else changed these settings; read them again before saving");
        }
        if (level == null) {
            level = new ShiftSettings(organisationId, scopeId);
        }
        level.replace(update.getWay(), update.getHoldMinutes(), update.getShortNoticeHoldMinutes(),
                update.getApplicationMinutes(), update.getLatestMinutesBeforeStart(),
                update.getMaxApplicantsPerShift(), update.getMaxWaitingPerCarer(),
                principal.auditActor(), clock.instant().truncatedTo(ChronoUnit.MICROS));
        ShiftSettings saved = repository.saveAndFlush(level);
        return ShiftSettingsResponse.of(organisationId, facilityId, saved, inherited(organisationId, facilityId));
    }

    private EffectiveShiftSettings inherited(UUID organisationId, UUID facilityId) {
        return facilityId == null ? EffectiveShiftSettings.DEFAULTS : defaults(organisationId);
    }

    private static UUID scope(UUID organisationId, UUID facilityId) {
        return facilityId == null ? organisationId : facilityId;
    }

    /** The organisation's own ID marks its defaults, so it can't be passed off as a care home. */
    private static void requireCareHome(UUID organisationId, UUID facilityId) {
        if (facilityId.equals(organisationId)) {
            throw new DomainValidationException("facilityId must be a care home");
        }
    }
}
