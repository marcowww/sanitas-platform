package com.healthcare.staffing.booking.controller;

import com.healthcare.staffing.booking.dto.ShiftSettingsResponse;
import com.healthcare.staffing.booking.dto.UpdateShiftSettingsRequest;
import com.healthcare.staffing.booking.service.ShiftSettingsService;
import com.healthcare.staffing.shared.security.SanitasPrincipal;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Without {@code facilityId}: the organisation's defaults. */
@RestController
@RequestMapping("/api/shift-settings")
public class ShiftSettingsController {

    private final ShiftSettingsService service;

    public ShiftSettingsController(ShiftSettingsService service) {
        this.service = service;
    }

    @GetMapping
    public ShiftSettingsResponse get(Authentication authentication, @RequestParam(required = false) UUID facilityId) {
        return service.get(SanitasPrincipal.fromAuthentication(authentication), facilityId);
    }

    @PutMapping
    public ShiftSettingsResponse update(
            Authentication authentication,
            @RequestParam(required = false) UUID facilityId,
            @Valid @RequestBody UpdateShiftSettingsRequest body) {
        return service.update(SanitasPrincipal.fromAuthentication(authentication), facilityId, body);
    }
}
