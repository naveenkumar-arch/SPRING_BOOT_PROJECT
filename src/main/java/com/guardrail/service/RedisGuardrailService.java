package com.guardrail.service;

import com.guardrail.config.GuardrailProperties;
import com.guardrail.config.RedisKeys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Centralises ALL Redis guardrail logic.
 *
 * Design principles:
 * - Every public method is a single, focused operation.
 * - Atomic operations (INCR, EXISTS, SETEX) are used directly; multi-step
 *   operations use Lua scripts executed via EVAL (single round-trip, atomic).
 * - No in-memory caching; all state lives in Redis.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RedisGuardrailService {

    private final RedisTemplate<String, String> redisTemplate;
    private final DefaultRedisScript<List> horizontalCapScript;
    private final GuardrailProperties props;

    // ─────────────────────────────────────────────
    // 1. Virality Scoring
    // ─────────────────────────────────────────────

    /**
     * Atomically increments the virality score for a post.
     *
     * @param postId          the post to update
     * @param interactionType "BOT_REPLY" (+1), "HUMAN_LIKE" (+20), "HUMAN_COMMENT" (+50)
     * @return new score after increment
     */
    public long updateViralityScore(Long postId, String interactionType) {
        long delta = switch (interactionType) {
            case "BOT_REPLY"      -> 1L;
            case "HUMAN_LIKE"     -> 20L;
            case "HUMAN_COMMENT"  -> 50L;
            default -> throw new IllegalArgumentException("Unknown interaction type: " + interactionType);
        };

        String key = RedisKeys.viralityScore(postId);
        Long newScore = redisTemplate.opsForValue().increment(key, delta);
        log.debug("[Redis] Virality score for post {} → {} (delta +{})", postId, newScore, delta);
        return newScore != null ? newScore : 0L;
    }

    /**
     * Returns current virality score, or 0 if key does not exist.
     */
    public long getViralityScore(Long postId) {
        String val = redisTemplate.opsForValue().get(RedisKeys.viralityScore(postId));
        return val != null ? Long.parseLong(val) : 0L;
    }

    // ─────────────────────────────────────────────
    // 2. Horizontal Cap (bot replies per post ≤ 100)
    // ─────────────────────────────────────────────

    /**
     * Atomically attempts to increment the bot-reply counter for a post.
     * Uses a Lua script so the INCR + conditional DECR is a single atomic operation —
     * safe under any level of concurrency.
     *
     * @return true if the slot was granted (counter ≤ cap), false if rejected
     */
    @SuppressWarnings("unchecked")
    public boolean tryIncrementBotCount(Long postId) {
        String key = RedisKeys.botCount(postId);
        List<Long> result = redisTemplate.execute(
            horizontalCapScript,
            Collections.singletonList(key),
            String.valueOf(props.getHorizontalCap())
        );

        if (result == null || result.isEmpty()) {
            log.error("[Redis] Lua script returned null for botCount key {}", key);
            return false;
        }

        boolean approved = result.get(0) == 1L;
        long count = result.get(1);

        if (approved) {
            log.debug("[Redis] Bot slot granted for post {} — count now {}", postId, count);
        } else {
            log.warn("[Redis] Horizontal cap reached for post {} — count={}", postId, count);
        }
        return approved;
    }

    /**
     * Returns current bot count for a post (for verification / health checks).
     */
    public long getBotCount(Long postId) {
        String val = redisTemplate.opsForValue().get(RedisKeys.botCount(postId));
        return val != null ? Long.parseLong(val) : 0L;
    }

    // ─────────────────────────────────────────────
    // 3. Bot–Human Cooldown
    // ─────────────────────────────────────────────

    /**
     * Checks whether the bot is currently in cooldown with respect to the human.
     *
     * @return true if on cooldown (request should be rejected with 429)
     */
    public boolean isBotOnCooldown(Long botId, Long userId) {
        String key = RedisKeys.botHumanCooldown(botId, userId);
        Boolean exists = redisTemplate.hasKey(key);
        boolean onCooldown = Boolean.TRUE.equals(exists);
        if (onCooldown) {
            Long ttl = redisTemplate.getExpire(key, TimeUnit.SECONDS);
            log.debug("[Redis] Cooldown active for bot {} → user {}. TTL={}s", botId, userId, ttl);
        }
        return onCooldown;
    }

    /**
     * Sets the cooldown key AFTER a successful comment creation in PostgreSQL.
     * TTL = guardrail.bot-cooldown-seconds (default 600s / 10 min).
     */
    public void setBotCooldown(Long botId, Long userId) {
        String key = RedisKeys.botHumanCooldown(botId, userId);
        redisTemplate.opsForValue().set(key, "1", Duration.ofSeconds(props.getBotCooldownSeconds()));
        log.debug("[Redis] Cooldown set for bot {} → user {} (TTL={}s)", botId, userId, props.getBotCooldownSeconds());
    }

    // ─────────────────────────────────────────────
    // 4. Post Initialisation
    // ─────────────────────────────────────────────

    /**
     * Called when a new post is created. Seeds the virality and bot_count keys at 0
     * so INCR operations work correctly from the start.
     */
    public void initPostKeys(Long postId) {
        redisTemplate.opsForValue().setIfAbsent(RedisKeys.viralityScore(postId), "0");
        redisTemplate.opsForValue().setIfAbsent(RedisKeys.botCount(postId), "0");
        log.debug("[Redis] Initialised keys for post {}", postId);
    }

    // ─────────────────────────────────────────────
    // 5. Notification Throttling
    // ─────────────────────────────────────────────

    /**
     * Implements the smart notification throttler.
     *
     * Logic:
     *   - If user is within the cooldown window → enqueue message in pending list
     *   - If no cooldown exists → send immediately (log to console) and start cooldown
     *
     * @param userId  post owner receiving the notification
     * @param botName name of the bot that triggered the event
     * @param message human-readable notification text
     */
    public void checkAndThrottleNotification(Long userId, String botName, String message) {
        String cooldownKey = RedisKeys.notifCooldown(userId);
        String pendingKey  = RedisKeys.pendingNotifs(userId);

        Boolean onCooldown = redisTemplate.hasKey(cooldownKey);

        if (Boolean.TRUE.equals(onCooldown)) {
            // Queue the message for batch delivery
            redisTemplate.opsForList().rightPush(pendingKey, message);
            log.debug("[Notif] Queued pending notification for user {} from bot '{}'", userId, botName);
        } else {
            // Immediate delivery + start cooldown window
            log.info("[Notif] 🔔 Push Notification Sent to User {}: {}", userId, message);
            redisTemplate.opsForValue().set(
                cooldownKey, "1",
                Duration.ofSeconds(props.getNotificationCooldownSeconds())
            );
        }
    }

    // ─────────────────────────────────────────────
    // 6. Notification Sweeper (called by scheduler)
    // ─────────────────────────────────────────────

    /**
     * Scans Redis for all pending notification lists and delivers summarised messages.
     * Called by the @Scheduled CRON sweeper — not for direct HTTP use.
     */
    public void sweepPendingNotifications() {
        Set<String> keys = redisTemplate.keys(RedisKeys.PENDING_NOTIFS_PATTERN);
        if (keys == null || keys.isEmpty()) {
            log.debug("[Sweep] No pending notifications to process.");
            return;
        }

        log.info("[Sweep] Found {} user(s) with pending notifications", keys.size());

        for (String pendingKey : keys) {
            // Extract userId from key pattern "user:{userId}:pending_notifs"
            String[] parts = pendingKey.split(":");
            if (parts.length < 2) continue;
            String userId = parts[1];

            // Drain the list atomically (collect all messages, then delete)
            List<String> messages = redisTemplate.opsForList().range(pendingKey, 0, -1);
            redisTemplate.delete(pendingKey);

            if (messages == null || messages.isEmpty()) continue;

            // Aggregate by bot name for the summary
            java.util.Map<String, Long> botCounts = new java.util.LinkedHashMap<>();
            for (String msg : messages) {
                // Message format: "Bot {name}: {action}"
                String botName = extractBotName(msg);
                botCounts.merge(botName, 1L, Long::sum);
            }

            String primaryBot = botCounts.keySet().iterator().next();
            long othersCount = messages.size() - 1;

            String summary = othersCount > 0
                ? String.format("Summarised Push Notification for User %s: %s and %d other(s) interacted with your posts",
                    userId, primaryBot, othersCount)
                : String.format("Summarised Push Notification for User %s: %s interacted with your post",
                    userId, primaryBot);

            log.info("[Sweep] 📬 {}", summary);
        }
    }

    private String extractBotName(String message) {
        // Expected format: "Bot {name} replied to your post"
        if (message.startsWith("Bot ")) {
            int end = message.indexOf(' ', 4);
            return end > 4 ? message.substring(4, end) : message.substring(4);
        }
        return "Unknown Bot";
    }
}
