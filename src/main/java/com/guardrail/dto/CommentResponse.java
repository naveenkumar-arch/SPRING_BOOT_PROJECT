package com.guardrail.dto;

import com.guardrail.entity.Comment;
import com.guardrail.entity.Comment.AuthorType;
import lombok.*;

import java.time.LocalDateTime;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class CommentResponse {
    private Long id;
    private Long postId;
    private Long authorId;
    private AuthorType authorType;
    private String content;
    private int depthLevel;
    private Long parentCommentId;
    private LocalDateTime createdAt;

    public static CommentResponse from(Comment c) {
        return CommentResponse.builder()
            .id(c.getId())
            .postId(c.getPost().getId())
            .authorId(c.getAuthorId())
            .authorType(c.getAuthorType())
            .content(c.getContent())
            .depthLevel(c.getDepthLevel())
            .parentCommentId(c.getParentComment() != null ? c.getParentComment().getId() : null)
            .createdAt(c.getCreatedAt())
            .build();
    }
}
