package com.example.scheduler.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.job.domain.ScheduleType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The scheduler's temporal contract.
 *
 * <p>Every test runs against a fixed {@link Clock}, which is the whole reason the
 * production code never calls {@code Instant.now()} inline: DST behaviour is
 * assertable in January.
 */
class CronScheduleCalculatorTest {

    private static final ZoneId CAT = ZoneId.of("Africa/Harare");
    private static final ZoneId LONDON = ZoneId.of("Europe/London");

    /** 2026-01-15 is a Thursday. 08:00 UTC is 10:00 CAT. */
    private static final Instant NOW = Instant.parse("2026-01-15T08:00:00Z");

    private final CronScheduleCalculator calculator =
            new CronScheduleCalculator(Clock.fixed(NOW, ZoneOffset.UTC));

    @Nested
    @DisplayName("Cron fields are read in the job's zone, not the server's")
    class ZoneInterpretation {

        @Test
        void weekdayEveningInCatResolvesToUtcPlusTwo() {
            // "every weekday at 6:30 PM" -- the brief's own example.
            Instant next = calculator.nextFireTime(
                    ScheduleType.RECURRING, "0 30 18 * * MON-FRI",
                    CAT.getId(), null, NOW).orElseThrow();

            // 18:30 CAT on the same Thursday == 16:30 UTC. The server's zone is
            // UTC, so a naive implementation would have produced 18:30Z.
            assertThat(next).isEqualTo(Instant.parse("2026-01-15T16:30:00Z"));
            assertThat(ZonedDateTime.ofInstant(next, CAT).getHour()).isEqualTo(18);
            assertThat(ZonedDateTime.ofInstant(next, CAT).getMinute()).isEqualTo(30);
        }

        @Test
        void theSameExpressionInUtcFiresTwoHoursLater() {
            Instant inCat = calculator.nextFireTime(
                    ScheduleType.RECURRING, "0 30 18 * * MON-FRI", CAT.getId(), null, NOW)
                    .orElseThrow();
            Instant inUtc = calculator.nextFireTime(
                    ScheduleType.RECURRING, "0 30 18 * * MON-FRI", "UTC", null, NOW)
                    .orElseThrow();

            assertThat(Duration.between(inCat, inUtc)).isEqualTo(Duration.ofHours(2));
        }

        @Test
        void weekendIsSkipped() {
            // Friday 2026-01-16, just after that day's 16:30Z fire.
            Instant afterFridayFire = Instant.parse("2026-01-16T17:00:00Z");

            Instant next = calculator.nextFireTime(
                    ScheduleType.RECURRING, "0 30 18 * * MON-FRI",
                    CAT.getId(), null, afterFridayFire).orElseThrow();

            // Monday, not Saturday.
            assertThat(next).isEqualTo(Instant.parse("2026-01-19T16:30:00Z"));
        }
    }

    @Nested
    @DisplayName("Daylight saving transitions never duplicate or reverse a fire time")
    class DaylightSaving {

        /**
         * Africa/Harare (the default zone) has no DST, so these cases are exercised
         * against a zone that does. A job may name any IANA zone, so the engine has
         * to be right for zones the default never encounters.
         */
        @Test
        void springForwardProducesStrictlyIncreasingDistinctFireTimes() {
            // BST begins 2026-03-29: 01:00 GMT jumps to 02:00 BST, so local 01:30
            // does not exist that day.
            List<Instant> fires = tenDailyFiresFrom("2026-03-26T00:00:00Z");

            assertThat(fires).doesNotHaveDuplicates();
            assertThat(fires).isSorted();
            assertOneFirePerLocalDay(fires);
        }

        @Test
        void fallBackFiresOnceInTheAmbiguousHour() {
            // BST ends 2026-10-25: 02:00 BST falls back to 01:00 GMT, so local
            // 01:30 occurs twice. It must still fire exactly once.
            List<Instant> fires = tenDailyFiresFrom("2026-10-22T00:00:00Z");

            assertThat(fires).doesNotHaveDuplicates();
            assertThat(fires).isSorted();

            long firesOnTransitionDay = fires.stream()
                    .filter(i -> ZonedDateTime.ofInstant(i, LONDON).toLocalDate()
                            .equals(java.time.LocalDate.of(2026, 10, 25)))
                    .count();
            assertThat(firesOnTransitionDay)
                    .as("the ambiguous local hour must yield exactly one execution")
                    .isEqualTo(1);
        }

        private List<Instant> tenDailyFiresFrom(String start) {
            CronScheduleCalculator c = new CronScheduleCalculator(
                    Clock.fixed(Instant.parse(start), ZoneOffset.UTC));
            return c.nextFireTimes(ScheduleType.RECURRING, "0 30 1 * * *",
                    LONDON.getId(), null, 10);
        }

        private void assertOneFirePerLocalDay(List<Instant> fires) {
            long distinctDays = fires.stream()
                    .map(i -> ZonedDateTime.ofInstant(i, LONDON).toLocalDate())
                    .distinct()
                    .count();
            assertThat(distinctDays)
                    .as("a daily cron must not fire twice on any local day")
                    .isEqualTo(fires.size());
        }
    }

    @Nested
    @DisplayName("Invalid input is rejected at the boundary")
    class Validation {

        @Test
        void rejectsMalformedCron() {
            assertThatThrownBy(() -> calculator.parseCron("not a cron"))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("not a valid six-field expression");
        }

        @Test
        void rejectsQuartzOnlyFieldsTheEngineCannotRun() {
            // The AI assistant must not be able to propose these either.
            assertThatThrownBy(() -> calculator.parseCron("0 0 12 L * ?"))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("unsupported field");
            assertThatThrownBy(() -> calculator.parseCron("0 0 12 ? * 6#3"))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("unsupported field");
        }

        @Test
        void rejectsUnknownTimezone() {
            assertThatThrownBy(() -> calculator.parseZone("Mars/Olympus_Mons"))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("not a valid IANA zone id");
        }

        @Test
        void rejectsScheduleFiringMoreOftenThanOncePerMinute() {
            // Without this guard, "run it constantly" is a self-inflicted DoS --
            // whether typed by a human or proposed by a model.
            var cron = calculator.parseCron("*/30 * * * * *");

            assertThatThrownBy(() -> calculator.assertNotTooFrequent(cron, CAT))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("minimum supported interval");
        }

        @Test
        void acceptsScheduleAtExactlyTheMinimumInterval() {
            var cron = calculator.parseCron("0 * * * * *"); // every minute
            calculator.assertNotTooFrequent(cron, CAT); // must not throw
        }
    }

    @Nested
    @DisplayName("One-off schedules")
    class OneOff {

        @Test
        void firesOnceThenNeverAgain() {
            Instant runAt = NOW.plus(Duration.ofHours(3));

            assertThat(calculator.nextFireTime(ScheduleType.ONE_OFF, null, CAT.getId(), runAt, NOW))
                    .contains(runAt);
            assertThat(calculator.nextFireTime(ScheduleType.ONE_OFF, null, CAT.getId(), runAt, runAt))
                    .isEmpty();
        }

        @Test
        void previewReturnsAtMostTheSingleRun() {
            Instant runAt = NOW.plus(Duration.ofHours(3));

            assertThat(calculator.nextFireTimes(ScheduleType.ONE_OFF, null, CAT.getId(), runAt, 5))
                    .containsExactly(runAt);
        }
    }

    @Test
    void previewReturnsTheRequestedNumberOfFutureRuns() {
        List<Instant> runs = calculator.nextFireTimes(
                ScheduleType.RECURRING, "0 30 18 * * MON-FRI", CAT.getId(), null, 5);

        assertThat(runs).hasSize(5).isSorted().doesNotHaveDuplicates();
        assertThat(runs.get(0)).isEqualTo(Instant.parse("2026-01-15T16:30:00Z"));
    }
}
