package com.healthcare.staffing.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

/** A row per carer that is only there to be locked while that carer's waiting requests are counted. */
@Entity
@Table(name = "shift_request_carers")
public class ShiftRequestCarer {

    @Id
    @Column(name = "carer_id", nullable = false)
    private UUID carerId;

    protected ShiftRequestCarer() {
    }

    public UUID getCarerId() { return carerId; }
}
