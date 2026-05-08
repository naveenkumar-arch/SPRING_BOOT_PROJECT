package com.guardrail.dto;

import com.guardrail.entity.Bot;
import lombok.*;

@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class BotResponse {
    private Long id;
    private String name;
    private String personaDescription;

    public static BotResponse from(Bot bot) {
        return BotResponse.builder()
            .id(bot.getId())
            .name(bot.getName())
            .personaDescription(bot.getPersonaDescription())
            .build();
    }
}
