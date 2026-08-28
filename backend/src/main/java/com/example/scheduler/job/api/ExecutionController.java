package com.example.scheduler.job.api;

import com.example.scheduler.common.PageResponse;
import com.example.scheduler.job.api.ExecutionDtos.ExecutionResponse;
import com.example.scheduler.job.api.ExecutionDtos.MetricsSummaryResponse;
import com.example.scheduler.job.app.ExecutionService;
import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.domain.JobExecution;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Validated
@Tag(name = "Executions", description = "Run history, manual triggering and cancellation")
public class ExecutionController {

    private static final int MAX_PAGE_SIZE = 100;

    private final ExecutionService executionService;

    public ExecutionController(ExecutionService executionService) {
        this.executionService = executionService;
    }

    @GetMapping("/executions")
    @Operation(summary = "Cross-job execution feed (paged, filterable)")
    public PageResponse<ExecutionResponse> list(
            @RequestParam(required = false) ExecutionStatus status,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(MAX_PAGE_SIZE) int size) {

        return toPage(executionService.search(null, status, from, to, newestFirst(page, size)));
    }

    @GetMapping("/jobs/{jobId}/executions")
    @Operation(summary = "Execution history for one job")
    public PageResponse<ExecutionResponse> listForJob(
            @PathVariable UUID jobId,
            @RequestParam(required = false) ExecutionStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(MAX_PAGE_SIZE) int size) {

        return toPage(executionService.search(jobId, status, null, null, newestFirst(page, size)));
    }

    @GetMapping("/executions/{id}")
    @Operation(summary = "Full detail for one execution, including failure reason")
    public ExecutionResponse get(@PathVariable UUID id) {
        return ExecutionResponse.from(executionService.get(id));
    }

    @PostMapping("/jobs/{jobId}/run")
    @Operation(summary = "Queue an immediate run (ADMIN). Returns at once; the run "
            + "is executed asynchronously by whichever replica claims it.")
    public ResponseEntity<ExecutionResponse> runNow(@PathVariable UUID jobId, Principal principal) {
        JobExecution execution = executionService.triggerNow(jobId, principal.getName());
        return ResponseEntity
                .created(URI.create("/api/v1/executions/" + execution.getId()))
                .body(ExecutionResponse.from(execution));
    }

    @PostMapping("/executions/{id}/cancel")
    @Operation(summary = "Cancel a run (ADMIN). A pending run is cancelled outright; "
            + "a running one is asked to stop and the handler observes it between steps.")
    public ResponseEntity<Map<String, Object>> cancel(@PathVariable UUID id, Principal principal) {
        boolean cancelledImmediately = executionService.cancel(id, principal.getName());
        return ResponseEntity.ok(Map.of(
                "cancelled", cancelledImmediately,
                "status", cancelledImmediately ? "CANCELLED" : "CANCELLATION_REQUESTED",
                "message", cancelledImmediately
                        ? "The run was cancelled before it started."
                        : "The run is in progress. It will stop at its next checkpoint."));
    }

    @GetMapping("/metrics/summary")
    @Operation(summary = "Counts by status, average duration, failure rate and scheduler lag")
    public MetricsSummaryResponse metrics() {
        return executionService.metricsSummary();
    }

    private PageRequest newestFirst(int page, int size) {
        return PageRequest.of(page, Math.min(size, MAX_PAGE_SIZE),
                Sort.by(Sort.Direction.DESC, "scheduledFor"));
    }

    private PageResponse<ExecutionResponse> toPage(Page<JobExecution> page) {
        return PageResponse.of(page.map(ExecutionResponse::from));
    }
}
