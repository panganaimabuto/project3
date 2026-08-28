package com.example.scheduler.ai;

import com.example.scheduler.ai.ChatDtos.ChatRequest;
import com.example.scheduler.ai.ChatDtos.ChatResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operations chat.
 *
 * <p>Note what is absent: there is no endpoint here that applies a change. When
 * the assistant proposes one, the console calls the ordinary REST endpoint named
 * in the proposal. Adding a "confirm" endpoint here would create a second path
 * to mutation that would need its own authorization and validation, which is
 * exactly the thing worth not building.
 */
@RestController
@RequestMapping("/api/v1/ai")
@Tag(name = "Operations chat", description = "Ask about jobs and executions; propose changes")
public class OpsChatController {

    private final OpsChatService chatService;

    public OpsChatController(OpsChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping("/chat/availability")
    @Operation(summary = "Whether a provider is configured for the chat")
    public Map<String, Object> availability() {
        boolean available = chatService.available();
        return Map.of(
                "available", available,
                "reason", available ? "" : "No AI provider configured. Set AI_PROVIDER to "
                        + "anthropic, openai or groq. The rest of the console is unaffected.");
    }

    @PostMapping("/chat")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Send a message to the operations assistant (ADMIN)",
            description = "Read-only tools execute during the call. A tool that would change "
                    + "state instead returns a proposedAction, which the console must render as "
                    + "a confirmation. Confirming calls the ordinary REST endpoint named in it, "
                    + "with the operator's own token and role checks.")
    public ResponseEntity<ChatResponse> chat(@Valid @RequestBody ChatRequest request) {
        return ResponseEntity.ok(chatService.chat(request));
    }
}
