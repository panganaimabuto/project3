package com.example.scheduler.ai;

import com.example.scheduler.ai.AiUnavailableException.Reason;
import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.job.domain.ScheduleType;
import com.example.scheduler.scheduling.CronScheduleCalculator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * The reason the AI cannot do damage.
 *
 * <p>Deterministic, provider-independent, and unchanged whether the proposal came
 * from a frontier model or from the offline regex parser. It runs the *same*
 * {@link CronScheduleCalculator} a hand-typed cron goes through, so there is no
 * second, weaker dialect for machine-authored schedules.
 *
 * <p>The gate, in order:
 * <ol>
 *   <li>{@code interpretation} is present -- the brief requires the operator be
 *       shown a plain-English restatement, so a reply without one is a schema
 *       mismatch, not a proposal with a blank field.</li>
 *   <li>{@code CronScheduleCalculator#parseCron} -- malformed expressions and the
 *       unsupported {@code L}/{@code W}/{@code #} dialect are rejected outright.</li>
 *   <li>{@code CronScheduleCalculator#parseZone} -- must be a real IANA zone.</li>
 *   <li>{@code CronScheduleCalculator#assertNotTooFrequent} -- measured on the
 *       first two real fire times. "Run it constantly" is the AI-specific abuse
 *       path, and it is a self-inflicted denial of service.</li>
 *   <li>A five-year sanity bound, checked here as well because a cron that fires
 *       exactly once ({@code 0 0 0 29 2 2099}) short-circuits the frequency check
 *       before it reaches the calculator's own lookahead test.</li>
 *   <li><b>{@code nextRuns} is recomputed.</b> Whatever the model claimed about
 *       when the schedule fires is discarded and replaced with ground truth, so
 *       the operator's confirmation is based on the engine's arithmetic rather
 *       than the model's.</li>
 *   <li>Confidence is clamped, and low confidence or an ambiguous request is
 *       guaranteed to carry a clarification -- the UI shows a question instead of
 *       a one-click confirm.</li>
 * </ol>
 *
 * <p>Every rejection leaves as {@link AiUnavailableException}. A rejected
 * proposal is not a client error: the operator's request was fine, the model's
 * answer was not, and the remedy is the manual cron field either way.
 */
@Component
public class ScheduleProposalValidator {

    private static final Logger log = LoggerFactory.getLogger(ScheduleProposalValidator.class);

    /** Below this, the UI asks a question rather than offering a one-click confirm. */
    public static final double MIN_CONFIRMABLE_CONFIDENCE = 0.6;

    /** How many fire times we compute for the review screen. */
    public static final int PREVIEW_COUNT = 5;

    /**
     * A next fire beyond this is a dead expression -- a hallucinated
     * {@code 0 0 0 29 2 *} that looks plausible and never runs.
     */
    private static final Duration MAX_LOOKAHEAD = Duration.ofDays(365L * 5);

    /** Used when a proposal is ambiguous but the adapter did not say what to ask. */
    private static final String DEFAULT_CLARIFICATION =
            "Please confirm the schedule -- for example \"every weekday at 6:30 PM\" "
                    + "or \"on the 1st of every month at 02:00\".";

    private final CronScheduleCalculator calculator;
    private final Clock clock;

    public ScheduleProposalValidator(CronScheduleCalculator calculator, Clock clock) {
        this.calculator = calculator;
        this.clock = clock;
    }

    /**
     * Accepts a proposal, or refuses it.
     *
     * @param raw         whatever the adapter produced; assumed hostile
     * @param defaultZone the zone to apply when the proposal names none
     * @return a proposal whose cron, zone and fire times are all verified here
     * @throws AiUnavailableException if the proposal is unusable for any reason
     */
    public ScheduleProposal validate(ScheduleProposal raw, ZoneId defaultZone) {
        if (raw == null) {
            throw new AiUnavailableException(Reason.SCHEMA_MISMATCH,
                    "The assistant returned no proposal.");
        }
        if (raw.interpretation() == null || raw.interpretation().isBlank()) {
            throw new AiUnavailableException(Reason.SCHEMA_MISMATCH,
                    "The assistant returned a schedule with no explanation of what it means.");
        }

        String timezone = (raw.timezone() == null || raw.timezone().isBlank())
                ? defaultZone.getId()
                : raw.timezone().trim();

        CronExpression cron;
        ZoneId zone;
        try {
            // Same parser, same dialect, same error messages as a hand-typed cron.
            cron = calculator.parseCron(raw.cronExpression());
            zone = requireIanaZone(timezone);
            calculator.assertNotTooFrequent(cron, zone);
        } catch (BadRequestException ex) {
            // The operator did nothing wrong; the model did. Log the rejected
            // expression -- this is the line that proves the gate is load-bearing.
            log.warn("Rejected {} proposal cron='{}' zone='{}': {}",
                    raw.providerUsed(), raw.cronExpression(), timezone, ex.getMessage());
            throw new AiUnavailableException(Reason.REJECTED_BY_VALIDATOR,
                    "The suggested schedule was not valid: " + ex.getMessage(), ex);
        }

        // Ground truth. Anything the model said about fire times is now gone.
        List<Instant> nextRuns = calculator.nextFireTimes(
                ScheduleType.RECURRING, raw.cronExpression().trim(), zone.getId(), null, PREVIEW_COUNT);

        if (nextRuns.isEmpty()) {
            throw new AiUnavailableException(Reason.REJECTED_BY_VALIDATOR,
                    "The suggested schedule never fires: " + raw.cronExpression().trim());
        }
        if (Duration.between(clock.instant(), nextRuns.get(0)).compareTo(MAX_LOOKAHEAD) > 0) {
            // Caught here rather than in assertNotTooFrequent, which returns early
            // when there is no second fire time to measure a gap against.
            throw new AiUnavailableException(Reason.REJECTED_BY_VALIDATOR,
                    "The suggested schedule does not fire within five years: "
                            + raw.cronExpression().trim());
        }

        double confidence = clamp(raw.confidence());
        boolean ambiguous = raw.ambiguous() || confidence < MIN_CONFIRMABLE_CONFIDENCE;
        String clarification = ambiguous
                ? (raw.clarification() == null || raw.clarification().isBlank()
                        ? DEFAULT_CLARIFICATION
                        : raw.clarification().trim())
                : null;

        return new ScheduleProposal(
                raw.cronExpression().trim(),
                zone.getId(),
                raw.interpretation().trim(),
                confidence,
                nextRuns,
                raw.aiGenerated(),
                raw.providerUsed(),
                ambiguous,
                clarification);
    }

    /**
     * Resolves a zone, refusing a fixed offset dressed up as one.
     *
     * <p>{@code ZoneId.of} accepts {@code +02:00} and {@code UTC+2} as happily as
     * {@code Africa/Harare}, and they are not equivalent: an offset has no DST
     * rules, so "every weekday at 6:30 PM" in {@code +02:00} silently drifts an
     * hour twice a year in half the world's zones. A model reaching for an offset
     * is a model that has not understood the question, and the brief is explicit
     * that the assistant must emit an IANA zone.
     *
     * @throws BadRequestException if the id is unparseable or is not a real zone
     */
    public ZoneId requireIanaZone(String timezone) {
        ZoneId zone = calculator.parseZone(timezone);
        if (!ZoneId.getAvailableZoneIds().contains(zone.getId())) {
            throw new BadRequestException(
                    "timezone must be an IANA zone id such as Africa/Harare, "
                            + "not a fixed offset: " + zone.getId());
        }
        return zone;
    }

    /** A model that reports 7.0 confidence is reporting nothing; treat it as 1.0. */
    private static double clamp(double confidence) {
        if (Double.isNaN(confidence)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, confidence));
    }
}
