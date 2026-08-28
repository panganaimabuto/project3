package com.example.scheduler.ai;

import com.example.scheduler.ai.AiDtos.ScheduleProposalRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The assistant's entire HTTP surface: one endpoint, and it is a read.
 *
 * <p>The resource is called {@code schedule-proposals} rather than
 * {@code schedules} because that is precisely what it returns. There is no
 * companion {@code PUT}, no {@code /apply}, and no job id anywhere in the
 * request or the response. Acting on a proposal means the operator reads it,
 * agrees with the five fire times the server computed, and sends an ordinary
 * {@code POST /api/v1/jobs} -- which re-runs every validator this proposal
 * already passed, because that endpoint has never heard of the assistant.
 */
@RestController
@RequestMapping("/api/v1/ai")
@Validated
@Tag(name = "AI", description = "Natural-language schedule assistant. Proposes only; never persists.")
public class ScheduleAssistantController {

    private final ScheduleAssistantService assistantService;

    public ScheduleAssistantController(ScheduleAssistantService assistantService) {
        this.assistantService = assistantService;
    }

    @PostMapping("/schedule-proposals")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(
            summary = "Propose a cron schedule from plain English (ADMIN)",
            description = """
                    Interprets a phrase such as "every weekday at 6:30 PM" and returns a \
                    candidate schedule for a human to review.

                    **This endpoint only proposes. It never persists anything.** No job is \
                    created, updated, enabled or deleted, and nothing is written to any \
                    table. To act on a proposal, send it back through POST /api/v1/jobs \
                    like any other schedule; that endpoint re-validates it from scratch.

                    The returned cron and timezone have already been parsed by the same \
                    calculator the scheduler runs on, and `nextRuns` is computed \
                    server-side -- the model's own claim about when a schedule fires is \
                    discarded. When `ambiguous` is true, show `clarification` and ask \
                    rather than offering a one-click confirm.

                    The manual cron field must remain available in the UI at all times: a \
                    503 here is a missing convenience, not a blocked workflow.""")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "A validated proposal. Nothing was saved."),
            @ApiResponse(responseCode = "400", description = "The request or timezone is unusable.",
                    content = @io.swagger.v3.oas.annotations.media.Content),
            @ApiResponse(responseCode = "403", description = "Caller is not an ADMIN.",
                    content = @io.swagger.v3.oas.annotations.media.Content),
            @ApiResponse(responseCode = "503",
                    description = "The assistant failed, or its answer did not survive validation. "
                            + "Fall back to the manual cron field.",
                    content = @io.swagger.v3.oas.annotations.media.Content)
    })
    public ScheduleProposal propose(@Valid @RequestBody ScheduleProposalRequest request) {
        return assistantService.propose(request.request(), request.timezone());
    }
}
