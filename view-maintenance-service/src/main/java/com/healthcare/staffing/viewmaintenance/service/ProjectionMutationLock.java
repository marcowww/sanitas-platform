package com.healthcare.staffing.viewmaintenance.service;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Serializes cross-topic projection mutations ({@code booking-events} and {@code carer-events})
 * within a {@code view-maintenance-service} instance so a carer snapshot/reconciliation cannot
 * race with concurrent {@code BookingBooked}, {@code BookingCancelled}, or {@code BookingPullout}
 * updates (RM-04 / #18).
 *
 * <p>Note: multi-instance horizontal scaling of {@code view-maintenance-service} will require
 * distributed Redis Lua/lock coordination in Phase 3 / Pre-Pilot hardening.</p>
 */
@Component
public class ProjectionMutationLock {

    private final ReentrantLock lock = new ReentrantLock(true);

    public void runLocked(Runnable action) {
        lock.lock();
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }
}
