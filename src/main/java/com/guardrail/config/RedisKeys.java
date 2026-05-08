package com.guardrail.config;

/**
 * Centralised Redis key naming conventions.
 *
 * Naming scheme:
 *   post:{postId}:virality_score   – running virality score for a post
 *   post:{postId}:bot_count        – number of bot replies on a post (cap: 100)
 *   cooldown:bot_{botId}:human_{userId}  – prevents a bot from spamming the same human
 *   user:{userId}:notif_cooldown   – notification rate-limiter per user
 *   user:{userId}:pending_notifs   – Redis LIST of queued notification messages
 */
public final class RedisKeys {

    private RedisKeys() {}

    public static String viralityScore(Long postId) {
        return "post:" + postId + ":virality_score";
    }

    public static String botCount(Long postId) {
        return "post:" + postId + ":bot_count";
    }

    public static String botHumanCooldown(Long botId, Long userId) {
        return "cooldown:bot_" + botId + ":human_" + userId;
    }

    public static String notifCooldown(Long userId) {
        return "user:" + userId + ":notif_cooldown";
    }

    public static String pendingNotifs(Long userId) {
        return "user:" + userId + ":pending_notifs";
    }

    /** Pattern for scanning all pending notification lists */
    public static final String PENDING_NOTIFS_PATTERN = "user:*:pending_notifs";
}
