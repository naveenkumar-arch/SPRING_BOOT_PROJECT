package com.guardrail.service;

import com.guardrail.dto.*;
import com.guardrail.entity.*;
import com.guardrail.entity.Comment.AuthorType;
import com.guardrail.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
@Slf4j
public class PostService {

    private final UserRepository userRepository;
    private final BotRepository  botRepository;
    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final LikeRepository likeRepository;
    private final RedisGuardrailService guardrailService;

    // ─────────────────────────────────────────────
    // Create Post
    // ─────────────────────────────────────────────

    /**
     * 1. Fetch or create User by username.
     * 2. Persist Post in PostgreSQL.
     * 3. Initialise Redis keys (virality_score = 0, bot_count = 0).
     */
    @Transactional
    public PostResponse createPost(CreatePostRequest req) {
        User author = userRepository.findByUsername(req.getUsername())
            .orElseGet(() -> userRepository.save(
                User.builder().username(req.getUsername()).build()
            ));

        Post post = postRepository.save(
            Post.builder()
                .author(author)
                .content(req.getContent())
                .build()
        );

        // Must seed keys AFTER JPA flush gives us the generated post ID
        guardrailService.initPostKeys(post.getId());

        log.info("[Post] Created post {} by user '{}'", post.getId(), author.getUsername());
        return PostResponse.from(post);
    }

    // ─────────────────────────────────────────────
    // Create Comment (with all guardrails)
    // ─────────────────────────────────────────────

    /**
     * Guardrail order (Redis-first, DB-second):
     *  1. Resolve depth_level (pure Java/JPA lookup)
     *  2. Vertical cap: depth > 20? → 400
     *  3. If BOT:
     *     a. Cooldown check (Redis EXISTS)          → 429 if on cooldown
     *     b. Horizontal cap (Lua INCR+guard)         → 429 if over cap
     *  4. Persist comment in PostgreSQL (@Transactional)
     *  5. Set cooldown key in Redis (AFTER successful DB write)
     *  6. Update virality score
     *  7. Trigger notification throttler
     */
    @Transactional
    public CommentResponse createComment(Long postId, CreateCommentRequest req) {
        // ── Resolve Post ──────────────────────────
        Post post = postRepository.findById(postId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "Post not found: " + postId));

        // ── Resolve depth ─────────────────────────
        int depthLevel = 0;
        Comment parentComment = null;
        if (req.getParentCommentId() != null) {
            parentComment = commentRepository.findById(req.getParentCommentId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Parent comment not found: " + req.getParentCommentId()));
            depthLevel = parentComment.getDepthLevel() + 1;
        }

        // ── Vertical cap ──────────────────────────
        if (depthLevel > 20) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Comment depth exceeds maximum of 20 levels (requested depth: " + depthLevel + ")");
        }

        // ── Bot-specific guardrails ────────────────
        if (req.getAuthorType() == AuthorType.BOT) {
            Long postOwnerId = post.getAuthor().getId();
            Long botId = req.getAuthorId();

            // Verify bot exists
            botRepository.findById(botId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Bot not found: " + botId));

            // 3a. Cooldown check (Redis EXISTS — sub-millisecond)
            if (guardrailService.isBotOnCooldown(botId, postOwnerId)) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Bot " + botId + " is on cooldown for user " + postOwnerId
                    + ". Try again in " + getRemainingCooldown(botId, postOwnerId) + "s");
            }

            // 3b. Horizontal cap (Lua script — atomic INCR with guard)
            if (!guardrailService.tryIncrementBotCount(postId)) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Post " + postId + " has reached the maximum of 100 bot replies");
            }

            // ── Persist comment ────────────────────
            Comment comment = persistComment(post, req, depthLevel, parentComment);

            // ── Set cooldown AFTER successful DB write ──
            guardrailService.setBotCooldown(botId, postOwnerId);

            // ── Virality ──────────────────────────
            guardrailService.updateViralityScore(postId, "BOT_REPLY");

            // ── Notification ──────────────────────
            String botName = botRepository.findById(botId)
                .map(Bot::getName).orElse("Bot-" + botId);
            String notifMsg = "Bot " + botName + " replied to your post";
            guardrailService.checkAndThrottleNotification(postOwnerId, botName, notifMsg);

            log.info("[Comment] Bot {} → post {} (depth={})", botId, postId, depthLevel);
            return CommentResponse.from(comment);
        }

        // ── Human comment (no rate limiting) ──────
        Comment comment = persistComment(post, req, depthLevel, parentComment);
        guardrailService.updateViralityScore(postId, "HUMAN_COMMENT");

        log.info("[Comment] User {} → post {} (depth={})", req.getAuthorId(), postId, depthLevel);
        return CommentResponse.from(comment);
    }

    // ─────────────────────────────────────────────
    // Like
    // ─────────────────────────────────────────────

    @Transactional
    public LikeResponse likePost(Long postId, LikeRequest req) {
        Post post = postRepository.findById(postId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "Post not found: " + postId));

        User user = userRepository.findById(req.getUserId())
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "User not found: " + req.getUserId()));

        // Upsert-style: ignore if already liked
        likeRepository.findByPostIdAndUserId(postId, req.getUserId())
            .orElseGet(() -> likeRepository.save(
                Like.builder().post(post).user(user).build()
            ));

        long newScore = guardrailService.updateViralityScore(postId, "HUMAN_LIKE");

        // Notify post owner
        String notifMsg = "User " + user.getUsername() + " liked your post";
        guardrailService.checkAndThrottleNotification(
            post.getAuthor().getId(), user.getUsername(), notifMsg);

        log.info("[Like] User {} liked post {} — virality now {}", user.getId(), postId, newScore);
        return new LikeResponse(postId, req.getUserId(), newScore);
    }

    // ─────────────────────────────────────────────
    // Helpers
    // ─────────────────────────────────────────────

    private Comment persistComment(Post post, CreateCommentRequest req,
                                   int depthLevel, Comment parentComment) {
        return commentRepository.save(
            Comment.builder()
                .post(post)
                .authorId(req.getAuthorId())
                .authorType(req.getAuthorType())
                .content(req.getContent())
                .depthLevel(depthLevel)
                .parentComment(parentComment)
                .build()
        );
    }

    private long getRemainingCooldown(Long botId, Long userId) {
        // Delegate to Redis TTL; approximate value for error message
        return 600L; // conservative fallback; actual TTL is in Redis
    }

    // ─────────────────────────────────────────────
    // Stats (for verification)
    // ─────────────────────────────────────────────

    public PostStatsResponse getPostStats(Long postId) {
        postRepository.findById(postId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "Post not found: " + postId));

        long dbCount = commentRepository.countByPostId(postId);
        long redisBotCount = guardrailService.getBotCount(postId);
        long viralityScore = guardrailService.getViralityScore(postId);

        return new PostStatsResponse(postId, dbCount, redisBotCount, viralityScore);
    }
}
