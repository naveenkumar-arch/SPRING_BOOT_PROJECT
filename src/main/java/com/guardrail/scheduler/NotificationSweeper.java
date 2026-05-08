package com.guardrail.scheduler;

import com.guardrail.service.RedisGuardrailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled sweeper that drains pending notification lists from Redis
 * and emits a summarised notification log per user.
 *
 * Schedule:
 *   fixedDelay = 300_000 ms (5 min) for testing
 *   Change to 900_000 ms (15 min) for production
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class NotificationSweeper {

    private final RedisGuardrailService guardrailService;

    @Scheduled(fixedDelayString = "${guardrail.notification-sweep-delay:300000}")
    public void sweepPendingNotifications() {
        log.info("[Sweep] ⏱  Running scheduled notification sweep...");
        try {
            guardrailService.sweepPendingNotifications();
        } catch (Exception e) {
            // Never let a sweep failure propagate — log and continue
            log.error("[Sweep] Error during notification sweep", e);
        }
        log.info("[Sweep] ✅ Sweep complete.");
    }
}
