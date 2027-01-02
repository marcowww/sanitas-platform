package com.healthcare.staffing.orchestration.scheduler;

import com.healthcare.staffing.orchestration.service.ShiftRequestOrchestrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically repairs stuck {@code RESERVING} shift requests and releases pending time blocks
 * using {@code internal:reconcile} credentials (#80 Section 5).
 */
@Component
public class ShiftRequestRepairScheduler {

    private static final Logger logger = LoggerFactory.getLogger(ShiftRequestRepairScheduler.class);

    private final ShiftRequestOrchestrationService shiftRequestOrchestrationService;

    public ShiftRequestRepairScheduler(ShiftRequestOrchestrationService shiftRequestOrchestrationService) {
        this.shiftRequestOrchestrationService = shiftRequestOrchestrationService;
    }

    @Scheduled(fixedDelayString = "${sanitas.shift-requests.repair-poll-interval-ms:30000}")
    public void repairUnfinishedShiftRequests() {
        int processed = shiftRequestOrchestrationService.runRepairCycle();
        if (processed > 0) {
            logger.info("Shift-request repair cycle processed {} unfinished request(s)", processed);
        }
    }
}
