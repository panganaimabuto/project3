package com.example.scheduler.ai;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request models for the schedule assistant. */
public final class AiDtos {

    private AiDtos() {
    }

    /**
     * One natural-language schedule request.
     *
     * <p>The 500-character cap is a security control, not a convenience: it is
     * the same limit named in the prompt design, it bounds cost per call, and it
     * removes room for the long preambles that injection attempts rely on.
     */
    @Schema(description = "A schedule described in plain English. Interpreted, never executed.")
    public record ScheduleProposalRequest(
            @NotBlank @Size(max = 500)
            @Schema(description = "Treated strictly as data to interpret.",
                    example = "every weekday at 6:30 PM")
            String request,

            @Schema(description = "IANA zone id to assume when the text names none. "
                    + "Defaults to app.default-timezone (Africa/Harare, CAT).",
                    example = "Africa/Harare")
            String timezone) {
    }
}
