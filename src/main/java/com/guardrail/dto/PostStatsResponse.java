package com.guardrail.dto;

import lombok.*;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor
public class PostStatsResponse {
    private Long postId;
    private long totalCommentsInDb;
    private long botCountInRedis;
    private long viralityScore;
}
