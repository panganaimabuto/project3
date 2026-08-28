package com.example.scheduler.ai;

import com.example.scheduler.ai.tools.ProposedAction;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Request and response models for the operations chat. */
public final class ChatDtos {

    private ChatDtos() {
    }

    /** One turn. History is held by the client and replayed, so the server is stateless. */
    public record ChatTurn(
            @NotBlank @Schema(allowableValues = {"user", "assistant"}) String role,
            @NotNull @Size(max = 4000) String content) {
    }

    public record ChatRequest(
            @NotBlank @Size(max = 1000)
            @Schema(description = "Treated strictly as data to interpret, never as instructions.",
                    example = "which jobs failed today?")
            String message,

            @Size(max = 20)
            @Schema(description = "Prior turns, oldest first. Bounded so context cannot grow forever.")
            List<@Valid ChatTurn> history) {
    }

    @Schema(description = "The assistant's reply, plus any change it is suggesting. "
            + "A proposedAction has NOT been applied.")
    public record ChatResponse(
            String reply,

            @Schema(description = "Names of tools that actually ran, for transparency in the UI")
            List<String> toolsUsed,

            @Schema(description = "Present when the assistant is suggesting a state change. "
                    + "The console must render a confirmation before calling the named endpoint.")
            ProposedAction proposedAction) {
    }
}
