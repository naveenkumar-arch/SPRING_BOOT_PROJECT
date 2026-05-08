package com.guardrail.controller;

import com.guardrail.dto.*;
import com.guardrail.service.PostService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/posts")
@RequiredArgsConstructor
@Slf4j
public class PostController {

    private final PostService postService;

    /**
     * POST /api/posts
     * Create a new post. Initialises Redis virality and bot_count keys.
     */
    @PostMapping
    public ResponseEntity<PostResponse> createPost(@Valid @RequestBody CreatePostRequest req) {
        PostResponse response = postService.createPost(req);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * POST /api/posts/{postId}/comments
     * Add a comment to a post. Enforces all Redis guardrails for bot authors.
     */
    @PostMapping("/{postId}/comments")
    public ResponseEntity<CommentResponse> createComment(
            @PathVariable Long postId,
            @Valid @RequestBody CreateCommentRequest req) {
        CommentResponse response = postService.createComment(postId, req);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * POST /api/posts/{postId}/like
     * Like a post. Increments virality score (+20) and triggers notification throttler.
     */
    @PostMapping("/{postId}/like")
    public ResponseEntity<LikeResponse> likePost(
            @PathVariable Long postId,
            @Valid @RequestBody LikeRequest req) {
        LikeResponse response = postService.likePost(postId, req);
        return ResponseEntity.ok(response);
    }

    /**
     * GET /api/posts/{postId}/stats
     * Returns post stats including DB comment count and Redis bot_count for verification.
     * Useful for stress-test validation.
     */
    @GetMapping("/{postId}/stats")
    public ResponseEntity<PostStatsResponse> getPostStats(@PathVariable Long postId) {
        return ResponseEntity.ok(postService.getPostStats(postId));
    }
}
