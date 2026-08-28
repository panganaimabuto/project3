package com.example.scheduler.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.scheduler.ai.AiUnavailableException.Reason;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Timeout, retry and breaker, without a provider or a wall-clock wait.
 *
 * <p>The breaker exists so that a dead provider costs one click rather than
 * every click, which is a claim about elapsed time -- so time is injected here
 * and stepped by hand rather than slept through.
 */
class AiCallGuardTest {

    private static final Instant START = Instant.parse("2026-01-15T08:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private AiCallGuard guard;

    @AfterEach
    void closeGuard() {
        if (guard != null) {
            guard.close();
        }
    }

    private AiCallGuard guard(Duration timeout) {
        guard = new AiCallGuard(clock, timeout);
        return guard;
    }

    private static AiUnavailableException failure(Reason reason) {
        return new AiUnavailableException(reason, reason.name());
    }

    @Nested
    @DisplayName("Retry")
    class Retry {

        @Test
        void spendsExactlyOneSecondAttemptOnARetryableFailure() {
            AtomicInteger calls = new AtomicInteger();

            String result = guard(Duration.ofSeconds(1)).call(() -> {
                if (calls.incrementAndGet() == 1) {
                    throw failure(Reason.PROVIDER_ERROR);
                }
                return "ok";
            });

            assertThat(result).isEqualTo("ok");
            assertThat(calls).hasValue(2);
        }

        @Test
        void givesUpAfterTheSecondAttemptRatherThanLoopingOnAnOutage() {
            AtomicInteger calls = new AtomicInteger();

            assertThatThrownBy(() -> guard(Duration.ofSeconds(1)).call(() -> {
                calls.incrementAndGet();
                throw failure(Reason.PROVIDER_ERROR);
            })).isInstanceOf(AiUnavailableException.class);

            assertThat(calls).hasValue(2);
        }

        @Test
        void doesNotRetryAFailureThatARetryCannotFix() {
            AtomicInteger calls = new AtomicInteger();

            assertThatThrownBy(() -> guard(Duration.ofSeconds(1)).call(() -> {
                calls.incrementAndGet();
                throw failure(Reason.RATE_LIMITED);
            })).isInstanceOf(AiUnavailableException.class);

            assertThat(calls).hasValue(1);
        }
    }

    @Nested
    @DisplayName("Timeout")
    class Timeouts {

        @Test
        void capsAWedgedCallAtTheConfiguredBudget() throws Exception {
            CountDownLatch released = new CountDownLatch(1);

            try {
                assertThatThrownBy(() -> guard(Duration.ofMillis(100)).call(() -> {
                    released.await(30, TimeUnit.SECONDS);
                    return "never";
                }))
                        .isInstanceOf(AiUnavailableException.class)
                        .extracting("reason")
                        .isEqualTo(Reason.TIMEOUT);
            } finally {
                released.countDown();
            }
        }

        @Test
        void translatesAnUnexpectedExceptionRatherThanLettingItEscape() {
            // The port's contract is one exception type. A NullPointerException from
            // inside a client library must not surface as a 500.
            assertThatThrownBy(() -> guard(Duration.ofSeconds(1)).call(() -> {
                throw new IllegalStateException("client library exploded");
            })).isInstanceOf(AiUnavailableException.class);
        }
    }

    @Nested
    @DisplayName("Circuit breaker")
    class Breaker {

        private void failOnce(AiCallGuard subject) {
            assertThatThrownBy(() -> subject.call(() -> {
                throw failure(Reason.RATE_LIMITED);
            })).isInstanceOf(AiUnavailableException.class);
        }

        @Test
        void opensAfterThreeConsecutiveFailuresAndThenStopsCallingOut() {
            AiCallGuard subject = guard(Duration.ofSeconds(1));
            for (int i = 0; i < AiCallGuard.FAILURE_THRESHOLD; i++) {
                failOnce(subject);
            }

            AtomicInteger calls = new AtomicInteger();
            assertThatThrownBy(() -> subject.call(calls::incrementAndGet))
                    .isInstanceOf(AiUnavailableException.class)
                    .extracting("reason")
                    .isEqualTo(Reason.CIRCUIT_OPEN);

            // The point of the breaker: the fourth click does not wait for a timeout.
            assertThat(calls).hasValue(0);
            assertThat(subject.isOpen()).isTrue();
        }

        @Test
        void aSingleSuccessResetsTheCountSoIntermittentFailuresNeverOpenIt() {
            AiCallGuard subject = guard(Duration.ofSeconds(1));

            failOnce(subject);
            failOnce(subject);
            subject.call(() -> "ok");
            failOnce(subject);
            failOnce(subject);

            assertThat(subject.isOpen()).isFalse();
        }

        @Test
        void closesAgainWhenAProbeSucceedsAfterSixtySeconds() {
            AiCallGuard subject = guard(Duration.ofSeconds(1));
            for (int i = 0; i < AiCallGuard.FAILURE_THRESHOLD; i++) {
                failOnce(subject);
            }
            assertThat(subject.isOpen()).isTrue();

            clock.advance(AiCallGuard.OPEN_FOR.plusSeconds(1));

            assertThat(subject.call(() -> "ok")).isEqualTo("ok");
            assertThat(subject.isOpen()).isFalse();
        }

        @Test
        void staysShutForTheWholeSixtySeconds() {
            AiCallGuard subject = guard(Duration.ofSeconds(1));
            for (int i = 0; i < AiCallGuard.FAILURE_THRESHOLD; i++) {
                failOnce(subject);
            }

            clock.advance(AiCallGuard.OPEN_FOR.minusSeconds(1));

            assertThatThrownBy(() -> subject.call(() -> "ok"))
                    .isInstanceOf(AiUnavailableException.class)
                    .extracting("reason")
                    .isEqualTo(Reason.CIRCUIT_OPEN);
        }
    }

    /** A clock the test steps by hand, so sixty seconds costs nothing to observe. */
    private static final class MutableClock extends Clock {

        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
