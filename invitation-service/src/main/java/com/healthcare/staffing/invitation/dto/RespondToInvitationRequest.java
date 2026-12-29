package com.healthcare.staffing.invitation.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@JsonIgnoreProperties(ignoreUnknown = false)
public class RespondToInvitationRequest {

    @NotNull(message = "decision is required")
    private InvitationDecision decision;

    @Size(max = 500, message = "reason must be at most 500 characters")
    private String reason;

    public RespondToInvitationRequest() {
    }

    public RespondToInvitationRequest(InvitationDecision decision, String reason) {
        this.decision = decision;
        this.reason = reason;
    }

    public InvitationDecision getDecision() { return decision; }
    public void setDecision(InvitationDecision decision) { this.decision = decision; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
