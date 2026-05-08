package com.guardrail.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor
public class BotRequest {
    @NotBlank(message = "name is required")
    private String name;
    private String personaDescription;
}
