package com.guardrail.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "guardrail")
@Getter
@Setter
public class GuardrailProperties {

    /** Maximum number of bot replies allowed per post */
    private int horizontalCap = 100;

    /** Maximum allowed comment depth (0-based, inclusive) */
    private int verticalCap = 20;

    /** Seconds a bot must wait before replying to the same human again */
    private int botCooldownSeconds = 600;

    /** Seconds a user must wait before receiving another direct push notification */
    private int notificationCooldownSeconds = 900;

    /** Delay in ms between scheduled notification sweeps */
    private long notificationSweepDelay = 300_000L;
}
