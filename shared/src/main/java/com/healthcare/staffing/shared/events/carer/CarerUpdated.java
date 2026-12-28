package com.healthcare.staffing.shared.events.carer;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public class CarerUpdated extends CarerEvent {
    @NotNull
    private CarerChanges changes;

    @NotNull
    private String updateReason;

    // Default constructor for Jackson
    public CarerUpdated() {
        super();
    }

    public CarerUpdated(UUID carerId, CarerChanges changes, String updateReason,
                        long aggregateVersion, String actorId) {
        super(carerId, aggregateVersion, actorId);
        this.changes = changes;
        this.updateReason = updateReason;
    }

    public CarerChanges getChanges() { return changes; }
    public void setChanges(CarerChanges changes) { this.changes = changes; }

    public String getUpdateReason() { return updateReason; }
    public void setUpdateReason(String updateReason) { this.updateReason = updateReason; }
}
