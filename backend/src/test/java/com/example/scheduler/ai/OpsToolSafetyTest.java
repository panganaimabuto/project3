package com.example.scheduler.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.scheduler.ai.tools.MutatingTools;
import com.example.scheduler.ai.tools.OpsTool;
import com.example.scheduler.ai.tools.ToolResult;
import com.example.scheduler.job.app.ExecutionService;
import com.example.scheduler.job.app.JobService;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.job.domain.ScheduleType;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The safety contract of the operations chat.
 *
 * <p>The brief forbids model output performing privileged actions without
 * deterministic validation and user confirmation. These tests pin that: a tool
 * whose name promises a change must never produce one, no matter what the model
 * asked for.
 */
@DisplayName("Mutating tools propose, and only propose")
class OpsToolSafetyTest {

    private JobService jobService;
    private ExecutionService executionService;
    private MutatingTools mutatingTools;
    private UUID jobId;

    @BeforeEach
    void setUp() {
        jobService = mock(JobService.class);
        executionService = mock(ExecutionService.class);
        mutatingTools = new MutatingTools(jobService);

        Job job = new Job("tester", Instant.parse("2026-01-15T08:00:00Z"));
        job.setName("Daily reconciliation report");
        job.setJobType(JobType.DATA_SUMMARY);
        job.setScheduleType(ScheduleType.RECURRING);
        job.setCronExpression("0 30 18 * * MON-FRI");
        job.setTimezone("Africa/Harare");
        job.setEnabled(true);
        jobId = UUID.randomUUID();
        when(jobService.get(any(UUID.class))).thenReturn(job);
    }

    private OpsTool tool(String name) {
        return mutatingTools.tools().stream()
                .filter(t -> t.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No such tool: " + name));
    }

    @Test
    void runJobNowDoesNotRunTheJob() {
        ToolResult result = tool("run_job_now").execute(Map.of("jobId", jobId.toString()));

        // The single most important assertion in this file.
        verify(executionService, never()).triggerNow(any(), any());

        assertThat(result.requiresConfirmation()).isTrue();
        assertThat(result.proposedAction().method()).isEqualTo("POST");
        assertThat(result.proposedAction().path()).endsWith("/run");
        // And the text handed back to the model cannot be read as "done".
        assertThat(result.data()).contains("has not run");
    }

    @Test
    void disablingAJobDoesNotDisableIt() {
        ToolResult result = tool("set_job_enabled")
                .execute(Map.of("jobId", jobId.toString(), "enabled", false));

        verify(jobService, never()).setEnabled(any(), anyBooleanValue(), any());

        assertThat(result.requiresConfirmation()).isTrue();
        assertThat(result.proposedAction().method()).isEqualTo("PATCH");
        assertThat(result.proposedAction().body()).containsEntry("enabled", false);
        assertThat(result.data()).contains("Nothing has changed yet");
    }

    @Test
    void cancellingAnExecutionDoesNotCancelIt() {
        UUID executionId = UUID.randomUUID();
        ToolResult result = tool("cancel_execution")
                .execute(Map.of("executionId", executionId.toString()));

        verify(executionService, never()).cancel(any(), any());

        assertThat(result.requiresConfirmation()).isTrue();
        assertThat(result.proposedAction().path()).contains(executionId.toString());
        assertThat(result.data()).contains("has not been cancelled");
    }

    @Test
    void everyProposalNamesAnExistingEndpointRatherThanAnAiSpecificOne() {
        // If a proposal ever pointed at an /ai/ path, this feature would have
        // grown a second mutation path with its own authorization to get wrong.
        for (OpsTool t : mutatingTools.tools()) {
            var action = switch (t.name()) {
                case "run_job_now" -> t.execute(Map.of("jobId", jobId.toString())).proposedAction();
                case "set_job_enabled" -> t.execute(
                        Map.of("jobId", jobId.toString(), "enabled", false)).proposedAction();
                case "cancel_execution" -> t.execute(
                        Map.of("executionId", UUID.randomUUID().toString())).proposedAction();
                default -> throw new AssertionError("Unhandled tool: " + t.name());
            };
            assertThat(action.path()).startsWith("/api/v1/");
            assertThat(action.path()).doesNotContain("/ai/");
            assertThat(action.summary()).isNotBlank();
            assertThat(action.consequence()).isNotBlank();
        }
    }

    @Test
    void aHallucinatedJobIdIsRejectedBeforeAnythingIsProposed() {
        assertThatThrownBy(() -> tool("run_job_now").execute(Map.of("jobId", "not-a-uuid")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be a UUID");
    }

    @Test
    void everyMutatingToolIsDeclaredAsMutating() {
        assertThat(mutatingTools.tools()).allMatch(OpsTool::mutating);
    }

    private static boolean anyBooleanValue() {
        return org.mockito.ArgumentMatchers.anyBoolean();
    }
}
