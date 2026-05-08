package com.guardrail.dto;

import com.guardrail.entity.Post;
import lombok.*;

import java.time.LocalDateTime;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PostResponse {
    private Long id;
    private String authorUsername;
    private Long authorId;
    private String content;
    private LocalDateTime createdAt;

    public static PostResponse from(Post post) {
        return PostResponse.builder()
            .id(post.getId())
            .authorUsername(post.getAuthor().getUsername())
            .authorId(post.getAuthor().getId())
            .content(post.getContent())
            .createdAt(post.getCreatedAt())
            .build();
    }
}
