package com.example.scheduler.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.scheduler.job.domain.ExecutionStatus;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The execution state machine. Illegal transitions must be impossible, not merely unusual. */
class ExecutionStatusTest {

    @Test
    void pendingMayOnlyStartOrBeCancelled() {
        assertThat(ExecutionStatus.PENDING.canTransitionTo(ExecutionStatus.RUNNING)).isTrue();
        assertThat(ExecutionStatus.PENDING.canTransitionTo(ExecutionStatus.CANCELLED)).isTrue();
        assertThat(ExecutionStatus.PENDING.canTransitionTo(ExecutionStatus.SUCCESS)).isFalse();
        assertThat(ExecutionStatus.PENDING.canTransitionTo(ExecutionStatus.FAILED)).isFalse();
    }

    @Test
    void runningMayFinishCancelOrBeRequeuedByTheReaper() {
        assertThat(ExecutionStatus.RUNNING.canTransitionTo(ExecutionStatus.SUCCESS)).isTrue();
        assertThat(ExecutionStatus.RUNNING.canTransitionTo(ExecutionStatus.FAILED)).isTrue();
        assertThat(ExecutionStatus.RUNNING.canTransitionTo(ExecutionStatus.CANCELLED)).isTrue();
        // A worker that died mid-execution leaves the row RUNNING with an expired
        // lease; the reaper returns it to PENDING for another attempt.
        assertThat(ExecutionStatus.RUNNING.canTransitionTo(ExecutionStatus.PENDING)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = ExecutionStatus.class, names = {"SUCCESS", "FAILED", "CANCELLED"})
    void terminalStatesAcceptNoFurtherTransition(ExecutionStatus terminal) {
        assertThat(terminal.isTerminal()).isTrue();
        assertThat(Arrays.stream(ExecutionStatus.values()).anyMatch(terminal::canTransitionTo))
                .as("%s must be terminal", terminal)
                .isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = ExecutionStatus.class, names = {"PENDING", "RUNNING"})
    void activeStatesAreNotTerminal(ExecutionStatus active) {
        assertThat(active.isTerminal()).isFalse();
    }

    @Test
    void noStateMayTransitionToItself() {
        for (ExecutionStatus status : ExecutionStatus.values()) {
            assertThat(status.canTransitionTo(status))
                    .as("%s -> %s must not be legal", status, status)
                    .isFalse();
        }
    }
}
