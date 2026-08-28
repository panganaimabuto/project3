package com.example.scheduler.job.api;

import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.domain.JobExecution;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.job.domain.TriggerType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Response models for execution history and operational views. */
public final class ExecutionDtos {

    private ExecutionDtos() {
    }

    @Schema(description = "One attempted run of a job, with full timing and failure detail.")
    public record ExecutionResponse(
            UUID id,
            UUID jobId,
            String jobName,
            JobType jobType,
            ExecutionStatus status,
            TriggerType triggerType,
            Instant scheduledFor,
            Instant startedAt,
            Instant finishedAt,
            Long durationMs,
            int attempt,
            UUID parentExecutionId,
            int progressPct,
            @Schema(description = "Which replica ran this. Useful when two are running.")
            String workerId,
            Map<String, Object> resultJson,
            String failureType,
            String failureReason,
            @Schema(description = "Quote this to find the run in the backend logs.")
            String correlationId,
            String triggeredBy) {

        public static ExecutionResponse from(JobExecution e) {
            return new ExecutionResponse(
                    e.getId(),
                    e.getJob().getId(),
                    e.getJob().getName(),
                    e.getJob().getJobType(),
                    e.getStatus(),
                    e.getTriggerType(),
                    e.getScheduledFor(),
                    e.getStartedAt(),
                    e.getFinishedAt(),
                    e.getDurationMs(),
                    e.getAttempt(),
                    e.getParentExecutionId(),
                    e.getProgressPct(),
                    e.getWorkerId(),
                    e.getResultJson(),
                    e.getFailureType(),
                    e.getFailureReason(),
                    e.getCorrelationId(),
                    e.getTriggeredBy());
        }
    }

    @Schema(description = "Operational summary for the console header.")
    public record MetricsSummaryResponse(
            Map<String, Long> byStatus,
            long totalExecutions,
            double averageDurationMs,
            @Schema(description = "Failed / (failed + succeeded), over completed runs only.")
            double failureRate,
            @Schema(description = "Seconds the oldest unclaimed run has been waiting. "
                    + "Sustained growth means workers cannot keep up.")
            double schedulerLagSeconds) {
    }
}
