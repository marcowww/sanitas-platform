package com.healthcare.staffing.invitation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = false)
public class WithdrawInvitationRequest {

    @Size(max = 500, message = "reason must be at most 500 characters")
    private String reason;

    public WithdrawInvitationRequest() {
    }

    public WithdrawInvitationRequest(String reason) {
        this.reason = reason;
    }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
