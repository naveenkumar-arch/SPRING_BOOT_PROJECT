package com.guardrail;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 🔥 Horizontal Cap Stress Test
 *
 * Fires 200 concurrent HTTP requests to POST /api/posts/{postId}/comments.
 * Exactly 100 should be accepted (201) and 100 rejected (429).
 *
 * This validates that the Lua-script atomic INCR + guard prevents any race condition
 * from allowing more than 100 bot replies.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Slf4j
public class HorizontalCapStressTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(DockerImageName.parse("postgres:15"))
        .withDatabaseName("test_db")
        .withUsername("test")
        .withPassword("test");

    @Container
    @SuppressWarnings("resource")
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7"))
        .withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;

    static Long postId;
    static Long botId;

    @BeforeAll
    static void setupData(@Autowired MockMvc mvc, @Autowired ObjectMapper om) throws Exception {
        // Create a user + post
        String postJson = om.writeValueAsString(Map.of(
            "username", "stress-test-user",
            "content", "This is a post for stress testing the horizontal cap"
        ));
        MvcResult postResult = mvc.perform(post("/api/posts")
                .contentType(MediaType.APPLICATION_JSON)
                .content(postJson))
            .andReturn();
        Map<?, ?> postResponse = om.readValue(postResult.getResponse().getContentAsString(), Map.class);
        postId = ((Number) postResponse.get("id")).longValue();

        // Create a bot
        String botJson = om.writeValueAsString(Map.of(
            "name", "StressBot",
            "personaDescription", "A bot used for stress testing"
        ));
        MvcResult botResult = mvc.perform(post("/api/bots")
                .contentType(MediaType.APPLICATION_JSON)
                .content(botJson))
            .andReturn();
        Map<?, ?> botResponse = om.readValue(botResult.getResponse().getContentAsString(), Map.class);
        botId = ((Number) botResponse.get("id")).longValue();

        log.info("🧪 Setup complete — postId={}, botId={}", postId, botId);
    }

    @Test
    @Order(1)
    void horizontalCapAllowsExactly100BotRepliesUnder200ConcurrentRequests() throws Exception {
        int totalRequests = 200;
        int expectedAccepted = 100;

        AtomicInteger accepted = new AtomicInteger(0);
        AtomicInteger rejected = new AtomicInteger(0);
        AtomicInteger errors   = new AtomicInteger(0);

        ExecutorService executor = Executors.newFixedThreadPool(50);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch  = new CountDownLatch(totalRequests);

        String commentBody = objectMapper.writeValueAsString(Map.of(
            "authorId",   botId,
            "authorType", "BOT",
            "content",    "Concurrent bot reply"
        ));

        // Prepare all tasks before releasing the start latch for maximum concurrency
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < totalRequests; i++) {
            futures.add(executor.submit(() -> {
                try {
                    startLatch.await(); // all threads wait here until released simultaneously
                    MvcResult result = mockMvc.perform(post("/api/posts/" + postId + "/comments")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(commentBody))
                        .andReturn();

                    int status = result.getResponse().getStatus();
                    if (status == 201) accepted.incrementAndGet();
                    else if (status == 429) rejected.incrementAndGet();
                    else errors.incrementAndGet();
                } catch (Exception e) {
                    log.error("Request failed", e);
                    errors.incrementAndGet();
                } finally {
                    doneLatch.countDown();
                }
            }));
        }

        // Release the flood gates
        startLatch.countDown();
        boolean finished = doneLatch.await(60, TimeUnit.SECONDS);
        executor.shutdown();

        assertThat(finished).as("All requests should complete within 60s").isTrue();

        log.info("🔥 Stress test results: accepted={}, rejected={}, errors={}",
            accepted.get(), rejected.get(), errors.get());

        // ─── CRITICAL ASSERTIONS ─────────────────────────────────────
        assertThat(errors.get())
            .as("No requests should error")
            .isEqualTo(0);

        assertThat(accepted.get())
            .as("Exactly 100 bot comments should be accepted (horizontal cap)")
            .isEqualTo(expectedAccepted);

        assertThat(rejected.get())
            .as("Exactly 100 bot comments should be rejected with 429")
            .isEqualTo(totalRequests - expectedAccepted);

        // ─── DB Verification ─────────────────────────────────────────
        MvcResult statsResult = mockMvc.perform(get("/api/posts/" + postId + "/stats"))
            .andReturn();
        Map<?, ?> stats = objectMapper.readValue(statsResult.getResponse().getContentAsString(), Map.class);

        long dbCount     = ((Number) stats.get("totalCommentsInDb")).longValue();
        long redisCount  = ((Number) stats.get("botCountInRedis")).longValue();

        log.info("📊 DB comment count={}, Redis bot_count={}, virality={}",
            dbCount, redisCount, stats.get("viralityScore"));

        assertThat(dbCount)
            .as("DB must contain exactly 100 comments, NOT 101")
            .isEqualTo(100L);

        assertThat(redisCount)
            .as("Redis bot_count must equal exactly 100")
            .isEqualTo(100L);
    }

    @Test
    @Order(2)
    void depthLimitRejectsCommentsExceedingLevel20() throws Exception {
        // Create a post for depth testing
        String postJson = objectMapper.writeValueAsString(Map.of(
            "username", "depth-test-user",
            "content",  "Depth limit test post"
        ));
        MvcResult postResult = mockMvc.perform(post("/api/posts")
                .contentType(MediaType.APPLICATION_JSON)
                .content(postJson))
            .andReturn();
        Long depthPostId = ((Number) objectMapper
            .readValue(postResult.getResponse().getContentAsString(), Map.class)
            .get("id")).longValue();

        // Build a chain of USER comments down to depth 20
        Long parentId = null;
        for (int depth = 0; depth <= 20; depth++) {
            Map<String, Object> body = new HashMap<>();
            body.put("authorId", 1L);
            body.put("authorType", "USER");
            body.put("content", "Depth " + depth + " comment");
            if (parentId != null) body.put("parentCommentId", parentId);

            MvcResult r = mockMvc.perform(post("/api/posts/" + depthPostId + "/comments")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(body)))
                .andReturn();

            assertThat(r.getResponse().getStatus())
                .as("Comment at depth %d should be accepted", depth)
                .isEqualTo(201);

            Map<?, ?> resp = objectMapper.readValue(r.getResponse().getContentAsString(), Map.class);
            parentId = ((Number) resp.get("id")).longValue();
        }

        // Now try depth 21 — must be rejected
        Map<String, Object> tooDeep = new HashMap<>();
        tooDeep.put("authorId", 1L);
        tooDeep.put("authorType", "USER");
        tooDeep.put("content", "This should fail — depth 21");
        tooDeep.put("parentCommentId", parentId);

        MvcResult r = mockMvc.perform(post("/api/posts/" + depthPostId + "/comments")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(tooDeep)))
            .andReturn();

        assertThat(r.getResponse().getStatus())
            .as("Comment at depth 21 should be rejected with 400")
            .isEqualTo(400);

        log.info("✅ Depth limit correctly enforced at level 20");
    }
}
