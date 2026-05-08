package com.guardrail.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor
public class CreatePostRequest {
    @NotBlank(message = "username is required")
    private String username;

    @NotBlank(message = "content is required")
    private String content;
}
