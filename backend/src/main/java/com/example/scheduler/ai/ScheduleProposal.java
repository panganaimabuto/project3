package com.example.scheduler.ai;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * A suggested schedule. Never a saved one.
 *
 * <p>This record is the entire output of the assistant. It carries no job id, no
 * version and no persistence hook, because the AI writes nothing: activating a
 * proposal is an ordinary authenticated {@code POST /api/v1/jobs} that re-runs
 * every validator a hand-typed cron would face.
 *
 * <p>{@code nextRuns} is the one field an operator is asked to trust, so it is
 * the one field the model is never allowed to supply. It is computed by
 * {@link ScheduleProposalValidator} from the cron itself -- see
 * {@code CronScheduleCalculator#nextFireTimes}.
 *
 * @param cronExpression six-field Spring cron, already parsed successfully
 * @param timezone       IANA zone id the cron fields are read in
 * @param interpretation plain English restatement of the schedule, shown to the
 *                       operator so they can spot a misread before confirming
 * @param confidence     0.0-1.0, clamped by the validator
 * @param nextRuns       server-computed fire times; the model's own claim is discarded
 * @param aiGenerated    false only for schedules the assistant declined to guess at
 * @param providerUsed   {@code mock}, {@code anthropic}, {@code openai} or {@code groq}
 * @param ambiguous      true when the request admits more than one reading
 * @param clarification  the question to ask the operator; null unless ambiguous
 */
@Schema(description = "A proposed schedule. Advisory only -- nothing is persisted by the endpoint that returns it.")
public record ScheduleProposal(
        @Schema(example = "0 30 18 * * MON-FRI")
        String cronExpression,

        @Schema(example = "Africa/Harare")
        String timezone,

        @Schema(description = "Plain English restatement. Rendered as text, never as markup.",
                example = "At 18:30 on Monday to Friday, Africa/Harare time.")
        String interpretation,

        @Schema(description = "0.0-1.0. Below 0.6 the UI must ask rather than offer a one-click confirm.")
        double confidence,

        @Schema(description = "Server-computed. Never supplied by a client or a model.")
        List<Instant> nextRuns,

        boolean aiGenerated,

        @Schema(example = "mock")
        String providerUsed,

        @Schema(description = "True when the request admits more than one reading.")
        boolean ambiguous,

        @Schema(description = "The question to put to the operator. Null unless the proposal is ambiguous.")
        String clarification) {
}
