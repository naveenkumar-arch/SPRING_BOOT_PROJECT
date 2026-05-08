package com.guardrail.service;

import com.guardrail.dto.BotRequest;
import com.guardrail.dto.BotResponse;
import com.guardrail.entity.Bot;
import com.guardrail.repository.BotRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class BotService {

    private final BotRepository botRepository;

    @Transactional
    public BotResponse createBot(BotRequest req) {
        Bot bot = botRepository.save(
            Bot.builder()
                .name(req.getName())
                .personaDescription(req.getPersonaDescription())
                .build()
        );
        log.info("[Bot] Created bot '{}' with id {}", bot.getName(), bot.getId());
        return BotResponse.from(bot);
    }
}
