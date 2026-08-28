package com.example.scheduler.job.app;

import com.example.scheduler.common.ApiExceptions.IllegalStateTransitionException;
import com.example.scheduler.common.ApiExceptions.NotFoundException;
import com.example.scheduler.common.CorrelationIdFilter;
import com.example.scheduler.job.api.ExecutionDtos.MetricsSummaryResponse;
import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobExecution;
import com.example.scheduler.job.domain.TriggerType;
import com.example.scheduler.job.infra.ExecutionSpecifications;
import com.example.scheduler.job.infra.JobExecutionRepository;
import com.example.scheduler.scheduling.ExecutionClaimStore;
import com.example.scheduler.scheduling.SchedulerMetrics;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Triggering, cancelling and inspecting executions. */
@Service
public class ExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ExecutionService.class);

    private final JobExecutionRepository executions;
    private final JobService jobService;
    private final ExecutionClaimStore claims;
    private final SchedulerMetrics metrics;
    private final Clock clock;

    public ExecutionService(JobExecutionRepository executions, JobService jobService,
                            ExecutionClaimStore claims, SchedulerMetrics metrics, Clock clock) {
        this.executions = executions;
        this.jobService = jobService;
        this.claims = claims;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Page<JobExecution> search(UUID jobId, ExecutionStatus status,
                                     Instant from, Instant to, Pageable pageable) {
        return executions.findAll(ExecutionSpecifications.filter(jobId, status, from, to), pageable);
    }

    @Transactional(readOnly = true)
    public JobExecution get(UUID id) {
        return executions.findByIdWithJob(id)
                .orElseThrow(() -> new NotFoundException("No execution with id " + id));
    }

    /**
     * Queues an immediate run.
     *
     * <p>Returns as soon as the row is written. Nothing executes on the request
     * thread: a worker on some replica picks it up within a poll interval, which
     * is what lets the console show PENDING then RUNNING then a result.
     *
     * <p>The row is written with {@code MANUAL}, which the partial unique index
     * deliberately excludes, so an operator can always force a run even when a
     * scheduled one exists for the same instant.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public JobExecution triggerNow(UUID jobId, String actor) {
        Job job = jobService.get(jobId);
        Instant now = clock.instant();

        if (job.getMaxConcurrent() > 0
                && claims.countRunningForJob(jobId) >= job.getMaxConcurrent()) {
            throw new IllegalStateTransitionException(
                    "Job '" + job.getName() + "' is already running its maximum of "
                            + job.getMaxConcurrent() + " concurrent execution(s)");
        }

        String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
        JobExecution execution = new JobExecution(
                job, TriggerType.MANUAL, now, 0, actor,
                correlationId == null ? UUID.randomUUID().toString() : correlationId, now);

        JobExecution saved = executions.save(execution);
        log.info("Manual run queued for job '{}' execution={} by={}",
                job.getName(), saved.getId(), actor);
        return saved;
    }

    /**
     * Cancels a run.
     *
     * <p>A PENDING run is cancelled outright by a guarded update, so it cannot
     * race a worker's claim. A RUNNING one can only be <em>asked</em> to stop --
     * a thread cannot be killed safely mid-work -- so the flag is set and the
     * handler observes it between units of work. The API reports which happened
     * rather than pretending both are the same.
     *
     * @return true if the run is now cancelled; false if cancellation was merely requested
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public boolean cancel(UUID executionId, String actor) {
        JobExecution execution = get(executionId);
        Instant now = clock.instant();

        if (execution.getStatus().isTerminal()) {
            throw new IllegalStateTransitionException(
                    "Execution is already " + execution.getStatus() + " and cannot be cancelled");
        }

        if (claims.cancelPending(executionId, now)) {
            log.info("Execution {} cancelled before it started, by {}", executionId, actor);
            return true;
        }
        if (claims.requestCancel(executionId)) {
            log.info("Cancellation requested for running execution {} by {}", executionId, actor);
            return false;
        }
        // Neither guarded update matched: it reached a terminal state in between.
        throw new IllegalStateTransitionException(
                "Execution finished before the cancellation could be applied");
    }

    @Transactional(readOnly = true)
    public MetricsSummaryResponse metricsSummary() {
        Map<String, Long> byStatus = new LinkedHashMap<>();
        long total = 0;
        for (ExecutionStatus status : ExecutionStatus.values()) {
            long count = executions.countByStatus(status);
            byStatus.put(status.name(), count);
            total += count;
        }

        long succeeded = byStatus.getOrDefault(ExecutionStatus.SUCCESS.name(), 0L);
        long failed = byStatus.getOrDefault(ExecutionStatus.FAILED.name(), 0L);
        long completed = succeeded + failed;
        // Rate over completed runs only: counting in-flight work as a success
        // would make the number drift as jobs start.
        double failureRate = completed == 0 ? 0d : (double) failed / completed;

        return new MetricsSummaryResponse(
                byStatus,
                total,
                executions.averageDurationMs().orElse(0d),
                failureRate,
                metrics.currentLagSeconds());
    }
}
