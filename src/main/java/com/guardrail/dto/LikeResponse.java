package com.guardrail.dto;

import lombok.*;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor
public class LikeResponse {
    private Long postId;
    private Long userId;
    private long newViralityScore;
}
