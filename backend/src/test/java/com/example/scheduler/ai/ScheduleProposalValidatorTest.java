package com.example.scheduler.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import com.example.scheduler.scheduling.CronScheduleCalculator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The gate. Everything else in this package is a convenience; this is the safety.
 *
 * <p>These tests are written from the position that the proposal is hostile --
 * that a model has returned something plausible-looking and wrong -- because
 * that is the only assumption under which the feature is safe to ship.
 */
class ScheduleProposalValidatorTest {

    private static final Instant NOW = Instant.parse("2026-01-15T08:00:00Z");
    private static final ZoneId CAT = ZoneId.of("Africa/Harare");

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final CronScheduleCalculator calculator = new CronScheduleCalculator(clock);
    private final ScheduleProposalValidator validator =
            new ScheduleProposalValidator(calculator, clock);

    /** A proposal that is fine in every respect except the fields a test overrides. */
    private static ScheduleProposal proposal(String cron, String zone) {
        return new ScheduleProposal(cron, zone, "At 18:30 on weekdays.", 0.9,
                List.of(), true, "openai", false, null);
    }

    @Nested
    @DisplayName("The cron must be one this engine can actually run")
    class CronDialect {

        @ParameterizedTest
        @ValueSource(strings = {
                "not a cron",
                "0 30 18 * *",              // five fields; Quartz-style, wrong dialect
                "0 30 18 * * MON-FRI extra",
                "0 99 18 * * *",            // minute out of range
                "0 30 25 * * *"             // hour out of range
        })
        void aValidJsonReplyCarryingAnInvalidCronIsRejected(String cron) {
            // The single most important test in the package: the model's JSON was
            // perfectly well-formed, and the schedule inside it was still refused.
            assertThatThrownBy(() -> validator.validate(proposal(cron, "Africa/Harare"), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .extracting("reason")
                    .isEqualTo(AiUnavailableException.Reason.REJECTED_BY_VALIDATOR);
        }

        @ParameterizedTest
        @ValueSource(strings = {"0 0 12 L * *", "0 0 12 * * 6#3", "0 0 12 W * *"})
        void rejectsTheUnsupportedLwAndHashDialect(String cron) {
            assertThatThrownBy(() -> validator.validate(proposal(cron, "Africa/Harare"), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .hasMessageContaining("unsupported field");
        }

        @Test
        void rejectsASubMinuteSchedule() {
            // "run it constantly" is the AI-specific abuse path: a self-inflicted DoS.
            assertThatThrownBy(() -> validator.validate(proposal("*/5 * * * * *", "UTC"), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .hasMessageContaining("minimum supported interval");
        }

        @Test
        void rejectsACronThatNeverFires() {
            assertThatThrownBy(() -> validator.validate(proposal("0 0 0 30 2 *", "UTC"), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .hasMessageContaining("never fire");
        }

        @Test
        void rejectsADeadExpressionWhoseNextFireIsDecadesAway() {
            // 29 February that is also a Monday: 2044. Plausible-looking, useless.
            assertThatThrownBy(() -> validator.validate(proposal("0 0 0 29 2 MON", "UTC"), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .hasMessageContaining("five years");
        }
    }

    @Nested
    @DisplayName("The five-year and never-fires guards stand on their own")
    class DefenceInDepth {

        /**
         * {@code assertNotTooFrequent} returns early when there is no second fire
         * time to measure a gap against, so its own lookahead check is skipped on
         * that path. These two tests stub it out to prove the validator's copies
         * are not decoration.
         */
        private ScheduleProposalValidator withFrequencyCheckDisabled(CronScheduleCalculator spy) {
            doNothing().when(spy).assertNotTooFrequent(any(), any());
            return new ScheduleProposalValidator(spy, clock);
        }

        @Test
        void refusesAFirstFireBeyondFiveYearsEvenIfTheFrequencyCheckPassed() {
            CronScheduleCalculator spied = spy(new CronScheduleCalculator(clock));

            assertThatThrownBy(() -> withFrequencyCheckDisabled(spied)
                    .validate(proposal("0 0 0 29 2 MON", "UTC"), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .hasMessageContaining("five years");
        }

        @Test
        void refusesAScheduleWithNoComputableFireTimes() {
            CronScheduleCalculator spied = spy(new CronScheduleCalculator(clock));
            doReturn(List.of()).when(spied)
                    .nextFireTimes(any(), anyString(), anyString(), any(), anyInt());

            assertThatThrownBy(() -> withFrequencyCheckDisabled(spied)
                    .validate(proposal("0 30 18 * * MON-FRI", "UTC"), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .hasMessageContaining("never fires");
        }
    }

    @Nested
    @DisplayName("The timezone must be a real zone")
    class Timezone {

        @ParameterizedTest
        @ValueSource(strings = {"CAT", "PST", "Middle/Earth", "Mars/Olympus"})
        void rejectsAnAbbreviationOrAnInventedZone(String zone) {
            assertThatThrownBy(() -> validator.validate(proposal("0 30 18 * * MON-FRI", zone), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .hasMessageContaining("timezone");
        }

        @ParameterizedTest
        @ValueSource(strings = {"UTC+2", "+02:00", "GMT+02:00"})
        void rejectsAFixedOffsetEvenThoughZoneIdWouldParseIt(String offset) {
            // java.time is happy with these; this scheduler is not. An offset has no
            // DST rules, so a schedule pinned to one drifts an hour twice a year.
            assertThatThrownBy(() -> validator.validate(proposal("0 30 18 * * MON-FRI", offset), CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .hasMessageContaining("IANA");
        }

        @ParameterizedTest
        @ValueSource(strings = {"Africa/Harare", "Europe/London", "UTC", "America/New_York"})
        void acceptsARealZone(String zone) {
            assertThat(validator.validate(proposal("0 30 18 * * MON-FRI", zone), CAT).timezone())
                    .isEqualTo(zone);
        }

        @Test
        void fallsBackToTheRequestZoneWhenTheProposalNamesNone() {
            assertThat(validator.validate(proposal("0 30 18 * * MON-FRI", null), CAT).timezone())
                    .isEqualTo("Africa/Harare");
        }
    }

    @Nested
    @DisplayName("Fire times are ours, not the model's")
    class FireTimes {

        @Test
        void discardsWhateverTheModelClaimedAndRecomputesFromTheCron() {
            List<Instant> fiction = List.of(
                    Instant.parse("1999-01-01T00:00:00Z"),
                    Instant.parse("2099-01-01T00:00:00Z"));
            ScheduleProposal lying = new ScheduleProposal("0 30 18 * * MON-FRI", "Africa/Harare",
                    "At 18:30 on weekdays.", 0.9, fiction, true, "openai", false, null);

            ScheduleProposal validated = validator.validate(lying, CAT);

            assertThat(validated.nextRuns())
                    .doesNotContainAnyElementsOf(fiction)
                    .hasSize(ScheduleProposalValidator.PREVIEW_COUNT)
                    // 18:30 CAT on the same Thursday is 16:30 UTC -- the zone is honoured.
                    .startsWith(Instant.parse("2026-01-15T16:30:00Z"))
                    .isSorted();
        }
    }

    @Nested
    @DisplayName("Confidence and clarification")
    class Confidence {

        @Test
        void lowConfidenceForcesAmbiguousAndGuaranteesAQuestionToAsk() {
            ScheduleProposal unsure = new ScheduleProposal("0 30 18 * * MON-FRI", "UTC",
                    "At 18:30 on weekdays.", 0.2, List.of(), true, "openai", false, null);

            ScheduleProposal validated = validator.validate(unsure, CAT);

            assertThat(validated.ambiguous()).isTrue();
            assertThat(validated.clarification()).isNotBlank();
        }

        @Test
        void anAmbiguousProposalWithNoQuestionGetsADefaultOne() {
            ScheduleProposal noQuestion = new ScheduleProposal("0 30 18 * * MON-FRI", "UTC",
                    "At 18:30 on weekdays.", 0.95, List.of(), true, "openai", true, "  ");

            assertThat(validator.validate(noQuestion, CAT).clarification()).isNotBlank();
        }

        @ParameterizedTest
        @ValueSource(doubles = {7.0, -3.0, Double.NaN, Double.POSITIVE_INFINITY})
        void clampsANonsenseConfidenceIntoRange(double reported) {
            ScheduleProposal odd = new ScheduleProposal("0 30 18 * * MON-FRI", "UTC",
                    "At 18:30 on weekdays.", reported, List.of(), true, "openai", false, null);

            assertThat(validator.validate(odd, CAT))
                    .extracting(ScheduleProposal::confidence, InstanceOfAssertFactories.DOUBLE)
                    .isBetween(0.0, 1.0);
        }

        @Test
        void aConfidentUnambiguousProposalCarriesNoClarification() {
            assertThat(validator.validate(proposal("0 30 18 * * MON-FRI", "UTC"), CAT)
                    .clarification()).isNull();
        }
    }

    @Nested
    @DisplayName("Shape")
    class Shape {

        @Test
        void refusesAProposalWithNoPlainEnglishInterpretation() {
            // The brief requires the operator be shown what the cron means. A reply
            // without it is a schema mismatch, not a proposal with a blank field.
            ScheduleProposal silent = new ScheduleProposal("0 30 18 * * MON-FRI", "UTC",
                    "  ", 0.9, List.of(), true, "openai", false, null);

            assertThatThrownBy(() -> validator.validate(silent, CAT))
                    .isInstanceOf(AiUnavailableException.class)
                    .extracting("reason")
                    .isEqualTo(AiUnavailableException.Reason.SCHEMA_MISMATCH);
        }

        @Test
        void refusesNothingAtAll() {
            assertThatThrownBy(() -> validator.validate(null, CAT))
                    .isInstanceOf(AiUnavailableException.class);
        }

        @Test
        void trimsTheFieldsItPassesOn() {
            ScheduleProposal padded = new ScheduleProposal("  0 30 18 * * MON-FRI  ",
                    " Africa/Harare ", "  At 18:30 on weekdays.  ", 0.9,
                    List.of(), true, "openai", false, null);

            assertThatCode(() -> {
                ScheduleProposal validated = validator.validate(padded, CAT);
                assertThat(validated.cronExpression()).isEqualTo("0 30 18 * * MON-FRI");
                assertThat(validated.interpretation()).isEqualTo("At 18:30 on weekdays.");
            }).doesNotThrowAnyException();
        }
    }
}
