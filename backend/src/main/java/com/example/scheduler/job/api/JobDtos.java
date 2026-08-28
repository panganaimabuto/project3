package com.example.scheduler.job.api;

import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.job.domain.MisfirePolicy;
import com.example.scheduler.job.domain.ScheduleType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request and response models for the jobs API. */
public final class JobDtos {

    private JobDtos() {
    }

    @Schema(description = "A new job definition. Cron and timezone are validated before persistence.")
    public record CreateJobRequest(
            @NotBlank @Size(max = 120)
            @Pattern(regexp = "[\\w .:/-]+", message = "may contain letters, digits, spaces and . : / _ -")
            String name,

            @Size(max = 1000) String description,

            @NotNull JobType jobType,

            @NotNull Map<String, Object> payload,

            @NotNull ScheduleType scheduleType,

            @Schema(description = "Six-field cron (second minute hour day-of-month month day-of-week). "
                    + "Required for RECURRING.", example = "0 30 18 * * MON-FRI")
            String cronExpression,

            @Schema(description = "Instant to run at. Required for ONE_OFF.")
            Instant runAt,

            @Schema(description = "IANA zone id. Defaults to app.default-timezone "
                    + "(Africa/Harare, CAT) when omitted.", example = "Africa/Harare")
            String timezone,

            Boolean enabled,

            @Min(1) @Max(10) Integer maxAttempts,
            @Min(1) @Max(3600) Integer backoffBaseSeconds,
            @Min(1) @Max(20) Integer maxConcurrent,
            MisfirePolicy misfirePolicy) {
    }

    @Schema(description = "A job update. 'version' must match the stored version or the write is rejected with 409.")
    public record UpdateJobRequest(
            @NotBlank @Size(max = 120)
            @Pattern(regexp = "[\\w .:/-]+", message = "may contain letters, digits, spaces and . : / _ -")
            String name,

            @Size(max = 1000) String description,

            @NotNull Map<String, Object> payload,

            @NotNull ScheduleType scheduleType,
            String cronExpression,
            Instant runAt,
            @Schema(description = "IANA zone id. Defaults to Africa/Harare (CAT) when omitted.")
            String timezone,

            @Min(1) @Max(10) Integer maxAttempts,
            @Min(1) @Max(3600) Integer backoffBaseSeconds,
            @Min(1) @Max(20) Integer maxConcurrent,
            MisfirePolicy misfirePolicy,

            @NotNull @Schema(description = "The version the client last read. Optimistic lock token.")
            Long version) {
    }

    public record SetEnabledRequest(@NotNull Boolean enabled) {
    }

    public record JobResponse(
            UUID id,
            String name,
            String description,
            JobType jobType,
            Map<String, Object> payload,
            ScheduleType scheduleType,
            String cronExpression,
            Instant runAt,
            String timezone,
            boolean enabled,
            Instant nextRunAt,
            int maxAttempts,
            int backoffBaseSeconds,
            int maxConcurrent,
            MisfirePolicy misfirePolicy,
            long version,
            String createdBy,
            Instant createdAt,
            Instant updatedAt,
            @Schema(description = "Server-computed. Never supplied by a client or a model.")
            List<Instant> upcomingRuns) {

        public static JobResponse from(Job job, List<Instant> upcomingRuns) {
            return new JobResponse(
                    job.getId(), job.getName(), job.getDescription(), job.getJobType(),
                    job.getPayload(), job.getScheduleType(), job.getCronExpression(),
                    job.getRunAt(), job.getTimezone(), job.isEnabled(), job.getNextRunAt(),
                    job.getMaxAttempts(), job.getBackoffBaseSeconds(), job.getMaxConcurrent(),
                    job.getMisfirePolicy(), job.getVersion(), job.getCreatedBy(),
                    job.getCreatedAt(), job.getUpdatedAt(), upcomingRuns);
        }
    }

    @Schema(description = "Deterministic schedule preview. No AI involved.")
    public record SchedulePreviewResponse(
            String cronExpression,
            String timezone,
            List<Instant> upcomingRuns) {
    }
}
