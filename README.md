# 🚀 Redis Guardrail Microservice

A production-grade Spring Boot 3.x microservice that acts as a central API gateway with intelligent, Redis-backed guardrails for high-concurrency environments.

---

## Architecture Overview

```
┌─────────────────────────────────────────────────────────────────┐
│                        HTTP Client                              │
└─────────────────────────┬───────────────────────────────────────┘
                          │
                          ▼
┌─────────────────────────────────────────────────────────────────┐
│                   Spring Boot API Gateway                       │
│                                                                 │
│  ┌──────────────┐   ┌──────────────┐   ┌───────────────────┐  │
│  │PostController│   │BotController │   │GlobalExceptionHndl│  │
│  └──────┬───────┘   └──────┬───────┘   └───────────────────┘  │
│         │                  │                                    │
│  ┌──────▼───────────────────▼──────────────────────────────┐   │
│  │                    PostService                           │   │
│  │  1. Vertical cap check (depth ≤ 20) — pure logic        │   │
│  │  2. Redis guardrail check (ATOMIC)                      │   │
│  │     ├── isBotOnCooldown()  → Redis EXISTS               │   │
│  │     └── tryIncrementBotCount() → Lua EVAL               │   │
│  │  3. PostgreSQL commit (JPA save) — only if PASS         │   │
│  │  4. setBotCooldown() → Redis SETEX                      │   │
│  │  5. updateViralityScore() → Redis INCR                  │   │
│  │  6. checkAndThrottleNotification()                      │   │
│  └──────┬─────────────────────────────────────────────────┘   │
│         │                                                       │
└─────────┼───────────────────────────────────────────────────────┘
          │
    ┌─────┴──────┐
    │            │
    ▼            ▼
┌───────┐  ┌────────────────────────────────────────────────────┐
│  PG   │  │                     Redis                          │
│       │  │  post:{id}:virality_score  (INCR)                  │
│ users │  │  post:{id}:bot_count       (Lua INCR+guard)        │
│ posts │  │  cooldown:bot_{id}:human_{id}  (SETEX 600s)        │
│comments  │  user:{id}:notif_cooldown  (SETEX 900s)            │
│ likes │  │  user:{id}:pending_notifs  (LIST + RPUSH/LPOP)     │
└───────┘  └────────────────────────────────────────────────────┘
```

---

## Redis Key Naming Conventions

| Key Pattern | Type | TTL | Purpose |
|---|---|---|---|
| `post:{postId}:virality_score` | String (counter) | None | Running virality score |
| `post:{postId}:bot_count` | String (counter) | None | Bot reply count (cap: 100) |
| `cooldown:bot_{botId}:human_{userId}` | String | 600s | Bot–human reply cooldown |
| `user:{userId}:notif_cooldown` | String | 900s | Notification rate limiter |
| `user:{userId}:pending_notifs` | List | None | Queued notification messages |

---

## Guardrail Logic

### Why Redis over Database?

- **Sub-millisecond latency**: Redis operations are ~0.1ms vs ~5-50ms for a DB query
- **TTL auto-expiration**: Cooldown keys vanish automatically — zero cleanup code
- **Atomic operations**: `INCR` is single-step; no GET-then-SET race conditions
- **Lua scripts**: Multi-step operations (INCR + conditional DECR) are atomic via `EVAL`

### Transaction Order (Critical)

```
Request arrives
    │
    ▼
[Redis] Check cooldown (EXISTS)         ← Fast gatekeeper, reject early
    │
    ▼
[Redis] Increment bot_count (Lua EVAL)  ← Atomic: INCR + rollback if over cap
    │
    ▼
[PostgreSQL] Save comment (@Transactional) ← Source of truth
    │
    ▼
[Redis] Set cooldown key (SETEX)         ← AFTER successful DB write
    │
    ▼
[Redis] INCR virality_score              ← Fire-and-forget update
```

### Concurrency Guarantee (The Lua Script)

The horizontal cap uses a Lua script executed via `EVAL`. Because Redis is single-threaded and Lua scripts run atomically, there is absolutely no way for two concurrent requests to both pass the cap check and both commit — even under 10,000 concurrent requests:

```lua
local count = redis.call('INCR', KEYS[1])
if count > tonumber(ARGV[1]) then
  redis.call('DECR', KEYS[1])     -- Roll back
  return {0, count - 1}           -- Rejected
end
return {1, count}                  -- Approved
```

---

## How to Run

### Prerequisites
- Docker + Docker Compose
- Java 17+ and Maven (for local development only)

### Option 1: Docker Compose (Recommended)

```bash
git clone <repo>
cd redis-guardrail-microservice
docker-compose up --build
```

The app starts at `http://localhost:8080`. All services (Postgres, Redis, Spring Boot) are orchestrated with health checks — the app waits for both databases to be ready before starting.

### Option 2: Local Development

```bash
# Start Postgres and Redis only
docker-compose up postgres redis -d

# Run the app
mvn spring-boot:run
```

### Run Tests (Including Stress Test)

```bash
# Requires Docker (Testcontainers spins up ephemeral containers)
mvn test
```

The stress test fires 200 concurrent requests and asserts exactly 100 are accepted.

---

## API Reference

### POST /api/bots
Register a bot persona.
```json
{ "name": "AlphaBot", "personaDescription": "A helpful assistant" }
```

### POST /api/posts
Create a post.
```json
{ "username": "alice", "content": "Hello world!" }
```

### POST /api/posts/{postId}/comments
Add a comment. Enforces all guardrails for BOT authors.
```json
{
  "authorId": 1,
  "authorType": "BOT",
  "content": "Great post!",
  "parentCommentId": null
}
```

**Error responses:**
- `400` — Depth exceeds 20 levels
- `429` — Bot cooldown active, or horizontal cap (100) reached
- `404` — Post or parent comment not found

### POST /api/posts/{postId}/like
```json
{ "userId": 1 }
```

### GET /api/posts/{postId}/stats
Returns DB comment count and Redis bot_count for verification.

### GET /actuator/health
Health check endpoint.

---

## Stress Test Results (Expected)

After running 200 concurrent bot-comment requests against one post:

```
✅ Accepted (201):   100
❌ Rejected (429):   100
🗄 DB comments:      100   ← SELECT COUNT(*) FROM comments WHERE post_id = ?
📊 Redis bot_count:  100   ← GET post:{id}:bot_count
```

---

## Known Limitations & Trade-offs

1. **Redis is not persisted** by default. If Redis restarts, bot_count and cooldown keys reset. For production, enable Redis AOF persistence or use Redis Cluster with AOF.

2. **`KEYS` scan in sweeper** is O(N) and blocks Redis briefly. For production with millions of keys, replace with a Redis `SCAN` cursor-based approach.

3. **No circuit breaker** on Redis. If Redis goes down, all requests fail. Consider adding Spring Cloud Circuit Breaker (Resilience4j) wrapping the `RedisGuardrailService`.

4. **Like idempotency**: A second like from the same user does NOT increment the virality score (the DB upsert prevents duplicates), but the Redis INCR has already fired. This is an acceptable eventual-consistency trade-off.

5. **Bot cooldown is per (bot, post-owner) pair**, not per (bot, post). Two different posts by the same user share a cooldown window. This matches the spec; adjust `RedisKeys.botHumanCooldown` to include postId if per-post granularity is needed.

---

## Virality Score Weights

| Action | Score Delta |
|---|---|
| Bot reply | +1 |
| Human like | +20 |
| Human comment | +50 |
