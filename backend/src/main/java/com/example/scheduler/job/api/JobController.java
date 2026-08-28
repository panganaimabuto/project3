package com.example.scheduler.job.api;

import com.example.scheduler.common.PageResponse;
import com.example.scheduler.job.api.JobDtos.CreateJobRequest;
import com.example.scheduler.job.api.JobDtos.JobResponse;
import com.example.scheduler.job.api.JobDtos.SchedulePreviewResponse;
import com.example.scheduler.job.api.JobDtos.SetEnabledRequest;
import com.example.scheduler.job.api.JobDtos.UpdateJobRequest;
import com.example.scheduler.job.app.JobService;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.job.domain.ScheduleType;
import com.example.scheduler.scheduling.CronScheduleCalculator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.security.Principal;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Validated
@Tag(name = "Jobs", description = "Job definitions and schedules")
public class JobController {

    /** Hard cap so a client cannot ask for the whole table in one page. */
    private static final int MAX_PAGE_SIZE = 100;

    private final JobService jobService;
    private final CronScheduleCalculator scheduleCalculator;

    public JobController(JobService jobService, CronScheduleCalculator scheduleCalculator) {
        this.jobService = jobService;
        this.scheduleCalculator = scheduleCalculator;
    }

    @GetMapping("/jobs")
    @Operation(summary = "List jobs (paged, filterable)")
    public PageResponse<JobResponse> list(
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) JobType jobType,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(MAX_PAGE_SIZE) int size,
            @RequestParam(defaultValue = "nextRunAt") String sort) {

        Sort sortSpec = switch (sort) {
            case "name" -> Sort.by(Sort.Direction.ASC, "name");
            case "createdAt" -> Sort.by(Sort.Direction.DESC, "createdAt");
            // Nulls last: a disabled job with no next run belongs at the bottom.
            default -> Sort.by(Sort.Order.asc("nextRunAt").nullsLast());
        };

        Page<Job> result = jobService.search(enabled, jobType, q,
                PageRequest.of(page, Math.min(size, MAX_PAGE_SIZE), sortSpec));
        return PageResponse.of(result.map(job -> JobResponse.from(job, jobService.upcomingRuns(job))));
    }

    @GetMapping("/jobs/{id}")
    @Operation(summary = "Fetch one job, including its next five computed fire times")
    public JobResponse get(@PathVariable UUID id) {
        Job job = jobService.get(id);
        return JobResponse.from(job, jobService.upcomingRuns(job));
    }

    @PostMapping("/jobs")
    @Operation(summary = "Create a job (ADMIN)")
    public ResponseEntity<JobResponse> create(@Valid @RequestBody CreateJobRequest request,
                                              Principal principal) {
        Job job = jobService.create(request, principal.getName());
        return ResponseEntity
                .created(URI.create("/api/v1/jobs/" + job.getId()))
                .body(JobResponse.from(job, jobService.upcomingRuns(job)));
    }

    @PutMapping("/jobs/{id}")
    @Operation(summary = "Update a job (ADMIN). Requires the current version; 409 on a stale write.")
    public JobResponse update(@PathVariable UUID id,
                              @Valid @RequestBody UpdateJobRequest request,
                              Principal principal) {
        Job job = jobService.update(id, request, principal.getName());
        return JobResponse.from(job, jobService.upcomingRuns(job));
    }

    @PatchMapping("/jobs/{id}/enabled")
    @Operation(summary = "Enable or disable a job (ADMIN)")
    public JobResponse setEnabled(@PathVariable UUID id,
                                  @Valid @RequestBody SetEnabledRequest request,
                                  Principal principal) {
        Job job = jobService.setEnabled(id, request.enabled(), principal.getName());
        return JobResponse.from(job, jobService.upcomingRuns(job));
    }

    @DeleteMapping("/jobs/{id}")
    @Operation(summary = "Soft-delete a job (ADMIN). Execution history is retained.")
    public ResponseEntity<Void> delete(@PathVariable UUID id, Principal principal) {
        jobService.delete(id, principal.getName());
        return ResponseEntity.noContent().build();
    }

    /**
     * Deterministic cron preview. No AI involvement -- this is the endpoint the UI
     * uses to show a human what a schedule actually means, including for a
     * proposal that came from the assistant.
     */
    @GetMapping("/schedules/preview")
    @Operation(summary = "Preview the next five fire times for a cron expression")
    public SchedulePreviewResponse preview(
            @RequestParam String cronExpression,
            @RequestParam(required = false) String timezone,
            @RequestParam(defaultValue = "5") @Min(1) @Max(20) int count) {

        String resolved = jobService.resolveTimezone(timezone);
        var cron = scheduleCalculator.parseCron(cronExpression);
        var zone = scheduleCalculator.parseZone(resolved);
        scheduleCalculator.assertNotTooFrequent(cron, zone);

        return new SchedulePreviewResponse(
                cronExpression.trim(),
                zone.getId(),
                scheduleCalculator.nextFireTimes(
                        ScheduleType.RECURRING, cronExpression, resolved, null, count));
    }
}
