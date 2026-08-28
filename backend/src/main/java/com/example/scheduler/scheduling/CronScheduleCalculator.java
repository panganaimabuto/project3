package com.example.scheduler.scheduling;

import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.ScheduleType;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * The single place where "when does this run next" is decided.
 *
 * <p>Rules, in full:
 * <ol>
 *   <li>Storage is always a UTC {@link Instant}. Containers run with {@code TZ=UTC}
 *       so a developer's laptop timezone cannot change behaviour.</li>
 *   <li>Cron fields are interpreted in the job's own IANA zone, never the server's.
 *       "Every weekday at 6:30 PM" is meaningless without one.</li>
 *   <li>DST spring-forward: a local time that does not exist that day is skipped;
 *       {@link CronExpression} advances to the next valid local time.</li>
 *   <li>DST fall-back: a local time that occurs twice fires once. We resolve the
 *       overlap to the earlier offset, and {@code nextRunAt} has already advanced
 *       past the second occurrence by the time it comes round.</li>
 *   <li>Dialect is Spring's six-field cron (seconds first). {@code L}, {@code W}
 *       and {@code #} are not supported and are rejected at the boundary, so the
 *       AI assistant cannot propose an expression the engine cannot run.</li>
 * </ol>
 */
@Component
public class CronScheduleCalculator {

    /**
     * A job may not fire more often than this. Without the guard, "run it
     * constantly" -- typed by a human or proposed by a model -- is a self-inflicted
     * denial of service.
     */
    public static final Duration MIN_INTERVAL = Duration.ofMinutes(1);

    /** A cron whose next fire is beyond this is almost certainly a dead expression. */
    private static final Duration MAX_LOOKAHEAD = Duration.ofDays(365L * 5);

    private final Clock clock;

    public CronScheduleCalculator(Clock clock) {
        this.clock = clock;
    }

    /** Parses a cron expression, or explains precisely why it is unusable. */
    public CronExpression parseCron(String cron) {
        if (cron == null || cron.isBlank()) {
            throw new BadRequestException("cronExpression must not be blank");
        }
        if (cron.contains("#") || cron.matches(".*\\b[LW]\\b.*")) {
            throw new BadRequestException(
                    "cronExpression uses an unsupported field (L, W or #). "
                            + "This scheduler accepts Spring's six-field syntax: "
                            + "second minute hour day-of-month month day-of-week");
        }
        try {
            return CronExpression.parse(cron.trim());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(
                    "cronExpression is not a valid six-field expression: " + cron.trim());
        }
    }

    /** Validates an IANA zone id such as {@code Africa/Harare}. */
    public ZoneId parseZone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            throw new BadRequestException("timezone must not be blank");
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (DateTimeException ex) {
            // ZoneRulesException extends DateTimeException, so this covers both an
            // unparseable id and a known-but-unavailable zone.
            throw new BadRequestException("timezone is not a valid IANA zone id: " + timezone.trim());
        }
    }

    /**
     * Rejects a schedule that fires more often than {@link #MIN_INTERVAL}.
     * Measured on the first two real fire times, not on the text of the expression.
     */
    public void assertNotTooFrequent(CronExpression cron, ZoneId zone) {
        ZonedDateTime from = ZonedDateTime.ofInstant(clock.instant(), zone);
        ZonedDateTime first = cron.next(from);
        if (first == null) {
            throw new BadRequestException("cronExpression will never fire again");
        }
        ZonedDateTime second = cron.next(first);
        if (second == null) {
            return; // Fires exactly once more; frequency is not a concern.
        }
        Duration gap = Duration.between(first, second);
        if (gap.compareTo(MIN_INTERVAL) < 0) {
            throw new BadRequestException(
                    "cronExpression fires every " + gap.toSeconds()
                            + "s; the minimum supported interval is " + MIN_INTERVAL.toSeconds() + "s");
        }
        if (Duration.between(clock.instant(), first.toInstant()).compareTo(MAX_LOOKAHEAD) > 0) {
            throw new BadRequestException(
                    "cronExpression does not fire within five years; check the day and month fields");
        }
    }

    /** The next fire time strictly after {@code after}, if there is one. */
    public Optional<Instant> nextFireTime(Job job, Instant after) {
        return nextFireTime(job.getScheduleType(), job.getCronExpression(),
                job.getTimezone(), job.getRunAt(), after);
    }

    public Optional<Instant> nextFireTime(ScheduleType scheduleType, String cronExpression,
                                          String timezone, Instant runAt, Instant after) {
        if (scheduleType == ScheduleType.ONE_OFF) {
            return runAt != null && runAt.isAfter(after) ? Optional.of(runAt) : Optional.empty();
        }
        ZoneId zone = parseZone(timezone);
        CronExpression cron = parseCron(cronExpression);
        ZonedDateTime next = cron.next(ZonedDateTime.ofInstant(after, zone));
        return Optional.ofNullable(skipSecondOccurrenceOfAmbiguousTime(next, cron, zone))
                .map(ZonedDateTime::toInstant);
    }

    /**
     * Drops the second firing of a local time that occurs twice.
     *
     * <p>When DST ends, a local time in the repeated hour maps to two real
     * instants. {@link CronExpression} matches on local fields, so it returns
     * both: a daily 01:30 job in Europe/London fires at 01:30 BST *and* again an
     * hour later at 01:30 GMT. That is a duplicate execution -- precisely what
     * this scheduler exists to prevent -- and it is not hypothetical: it was
     * caught by {@code fallBackFiresOnceInTheAmbiguousHour}.
     *
     * <p>The rule is "earliest offset wins": we keep the firing whose offset is
     * the first of the valid offsets for that local time, and skip the rest. The
     * bounded loop guards against a zone whose rules produce another ambiguous
     * candidate immediately afterwards.
     */
    private ZonedDateTime skipSecondOccurrenceOfAmbiguousTime(ZonedDateTime candidate,
                                                              CronExpression cron,
                                                              ZoneId zone) {
        ZoneRules rules = zone.getRules();
        for (int guard = 0; candidate != null && guard < 4; guard++) {
            List<ZoneOffset> validOffsets = rules.getValidOffsets(candidate.toLocalDateTime());
            boolean unambiguous = validOffsets.size() < 2;
            if (unambiguous || candidate.getOffset().equals(validOffsets.get(0))) {
                return candidate;
            }
            candidate = cron.next(candidate);
        }
        return candidate;
    }

    /**
     * The next {@code count} fire times.
     *
     * <p>This is what the UI shows before a schedule is saved, and what the AI
     * proposal review screen shows. The model's own claim about when a cron fires
     * is always discarded in favour of this.
     */
    public List<Instant> nextFireTimes(ScheduleType scheduleType, String cronExpression,
                                       String timezone, Instant runAt, int count) {
        List<Instant> result = new ArrayList<>(count);
        Instant cursor = clock.instant();
        for (int i = 0; i < count; i++) {
            Optional<Instant> next =
                    nextFireTime(scheduleType, cronExpression, timezone, runAt, cursor);
            if (next.isEmpty()) {
                break;
            }
            result.add(next.get());
            cursor = next.get();
        }
        return result;
    }
}
