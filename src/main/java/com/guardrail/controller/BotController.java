package com.guardrail.controller;

import com.guardrail.dto.BotRequest;
import com.guardrail.dto.BotResponse;
import com.guardrail.service.BotService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/bots")
@RequiredArgsConstructor
public class BotController {

    private final BotService botService;

    /**
     * POST /api/bots
     * Register a new bot persona.
     */
    @PostMapping
    public ResponseEntity<BotResponse> createBot(@Valid @RequestBody BotRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(botService.createBot(req));
    }
}
