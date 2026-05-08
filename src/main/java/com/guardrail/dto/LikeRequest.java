package com.guardrail.dto;

import jakarta.validation.constraints.NotNull;
import lombok.*;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor
public class LikeRequest {
    @NotNull(message = "userId is required")
    private Long userId;
}
