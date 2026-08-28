package com.example.scheduler.ai.tools;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

/**
 * A state change the assistant is suggesting, which has not happened.
 *
 * <p>The console renders this as a confirmation card. On confirm it calls
 * {@link #method} {@link #path} -- an ordinary REST endpoint, with the
 * operator's own token and the same role checks as any other request. The
 * assistant never holds credentials and never performs the call.
 */
@Schema(description = "A suggested change awaiting explicit human confirmation. Nothing has happened yet.")
public record ProposedAction(
        @Schema(description = "Tool that produced this, for display and audit", example = "run_job_now")
        String tool,

        @Schema(description = "HTTP method the console should use on confirmation", example = "POST")
        String method,

        @Schema(description = "Existing REST path to call on confirmation",
                example = "/api/v1/jobs/1f8a.../run")
        String path,

        @Schema(description = "Request body for the confirmation call, or null")
        Map<String, Object> body,

        @Schema(description = "Plain-English description of the effect, shown on the confirm button",
                example = "Run 'Daily reconciliation report' immediately")
        String summary,

        @Schema(description = "What an operator should know before agreeing",
                example = "This starts an extra run now, in addition to the schedule.")
        String consequence) {
}
