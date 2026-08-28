package com.example.scheduler.scheduling;

import com.example.scheduler.common.CorrelationIdFilter;
import com.example.scheduler.execution.JobCancelledException;
import com.example.scheduler.execution.JobContext;
import com.example.scheduler.execution.JobHandler;
import com.example.scheduler.execution.JobHandlerRegistry;
import com.example.scheduler.job.app.JobPayloadValidator;
import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobExecution;
import com.example.scheduler.job.infra.JobExecutionRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Claims due executions and runs them.
 *
 * <p>This is the half of the design that is deliberately <em>not</em> serialised.
 * Every replica polls the same queue; {@code FOR UPDATE SKIP LOCKED} makes them
 * claim disjoint sets without any coordinator, so adding a replica adds capacity.
 * Compare {@link Materializer}, where the decision is single-writer.
 *
 * <p>Handlers run on virtual threads, so a job that spends its life blocked on
 * sleep or I/O costs almost nothing to hold open.
 */
@Component
@ConditionalOnProperty(name = "app.scheduler.enabled", havingValue = "true", matchIfMissing = true)
public class Worker {

    private static final Logger log = LoggerFactory.getLogger(Worker.class);

    private final ExecutionClaimStore claims;
    private final JobExecutionRepository executions;
    private final JobHandlerRegistry handlers;
    private final JobPayloadValidator payloadValidator;
    private final SchedulerMetrics metrics;
    private final SchedulerProperties properties;
    private final WorkerIdentity identity;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    /** Bounds in-flight work per replica so one burst cannot exhaust the pool. */
    private final Semaphore capacity;

    public Worker(ExecutionClaimStore claims, JobExecutionRepository executions,
                  JobHandlerRegistry handlers, JobPayloadValidator payloadValidator,
                  SchedulerMetrics metrics, SchedulerProperties properties,
                  WorkerIdentity identity, ObjectMapper objectMapper, Clock clock) {
        this.claims = claims;
        this.executions = executions;
        this.handlers = handlers;
        this.payloadValidator = payloadValidator;
        this.metrics = metrics;
        this.properties = properties;
        this.identity = identity;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.capacity = new Semaphore(properties.maxConcurrentPerInstance());
    }

    @Scheduled(fixedDelayString = "${app.scheduler.worker-poll-interval-ms:1000}")
    public void pollAndExecute() {
        // Never claim more than we can immediately start; claimed-but-unstarted
        // work would sit RUNNING with a ticking lease and nobody running it.
        int free = capacity.availablePermits();
        if (free <= 0) {
            return;
        }
        int batch = Math.min(properties.workerBatchSize(), free);

        Instant now = clock.instant();
        Instant leaseExpiry = now.plusSeconds(properties.leaseDurationSeconds());

        List<UUID> claimed;
        try {
            claimed = claims.claimDue(identity.id(), now, leaseExpiry, batch);
        } catch (RuntimeException ex) {
            log.error("Claim query failed on worker {}", identity.id(), ex);
            return;
        }
        if (claimed.isEmpty()) {
            return;
        }

        log.info("Worker {} claimed {} execution(s)", identity.id(), claimed.size());
        for (UUID executionId : claimed) {
            capacity.acquireUninterruptibly();
            executor.submit(() -> {
                try {
                    runOne(executionId);
                } finally {
                    capacity.release();
                }
            });
        }
    }

    private void runOne(UUID executionId) {
        JobExecution execution = executions.findByIdWithJob(executionId).orElse(null);
        if (execution == null) {
            log.warn("Claimed execution {} vanished before it could run", executionId);
            return;
        }
        Job job = execution.getJob();

        // MDC does not cross thread boundaries, so the correlation id has to be
        // re-established here explicitly. Without this, a failure in a background
        // job is untraceable from the UI error that reported it.
        String correlationId = execution.getCorrelationId() != null
                ? execution.getCorrelationId()
                : UUID.randomUUID().toString();
        MDC.put(CorrelationIdFilter.MDC_KEY, correlationId);
        MDC.put("jobId", job.getId().toString());
        MDC.put("executionId", executionId.toString());

        Instant startedAt = clock.instant();
        metrics.recordClaimLatency(execution.getScheduledFor(), startedAt);

        try {
            Object payload = payloadValidator.validate(job.getJobType(), job.getPayload());
            JobHandler handler = handlers.get(job.getJobType());

            log.info("Executing job '{}' type={} attempt={} on worker {}",
                    job.getName(), job.getJobType(), execution.getAttempt(), identity.id());

            Map<String, Object> result = handler.execute(
                    new WorkerJobContext(executionId, job.getId(), payload));

            complete(execution, job, startedAt, ExecutionStatus.SUCCESS, result, null, null);

        } catch (JobCancelledException ex) {
            complete(execution, job, startedAt, ExecutionStatus.CANCELLED, null, null, ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            complete(execution, job, startedAt, ExecutionStatus.FAILED, null,
                    "INTERRUPTED", "The worker was shutting down");
        } catch (Exception ex) {
            log.warn("Job '{}' execution {} failed", job.getName(), executionId, ex);
            complete(execution, job, startedAt, ExecutionStatus.FAILED, null,
                    ex.getClass().getSimpleName(), ex.getMessage());
        } finally {
            MDC.clear();
        }
    }

    /**
     * Records the outcome.
     *
     * <p>Deliberately not {@code @Transactional}: this is called from
     * {@link #runOne} inside the same bean, so a proxy-based annotation here
     * would be silently inert. Each guarded UPDATE is atomic on its own, which is
     * what actually matters -- two workers cannot both finalise the same row.
     *
     * <p>Known window: if this replica dies between finalising a FAILED execution
     * and enqueuing its retry, the retry is lost. The lease reaper does not cover
     * it, because the row is already terminal. Closing it properly means an
     * outbox, which is more machinery than a four-day build warrants; it is listed
     * as a known limitation rather than left as a surprise.
     */
    private void complete(JobExecution execution, Job job, Instant startedAt,
                            ExecutionStatus status, Map<String, Object> result,
                            String failureType, String failureReason) {
        Instant finishedAt = clock.instant();
        long durationMs = Duration.between(startedAt, finishedAt).toMillis();
        UUID id = execution.getId();

        boolean applied = switch (status) {
            case SUCCESS -> claims.finishSuccess(id, identity.id(), finishedAt, durationMs,
                    toJson(result));
            case FAILED -> claims.finishFailure(id, identity.id(), finishedAt, durationMs,
                    failureType, failureReason);
            case CANCELLED -> claims.finishCancelled(id, identity.id(), finishedAt, durationMs);
            default -> false;
        };

        if (!applied) {
            // The guarded UPDATE matched nothing: the reaper reclaimed this row, or
            // it was already terminal. Someone else owns the outcome now, so do not
            // schedule a retry on top of theirs.
            log.warn("Could not finalise execution {} as {}; it is no longer owned by worker {}",
                    id, status, identity.id());
            return;
        }

        metrics.recordExecution(job.getJobType().name(), status, durationMs);
        log.info("Execution {} finished status={} durationMs={}", id, status, durationMs);

        if (status == ExecutionStatus.FAILED) {
            scheduleRetryIfAttemptsRemain(execution, job, finishedAt);
        }
    }

    /**
     * Queues the next attempt with exponential backoff and jitter.
     *
     * <p>A new row rather than a reset of the old one: the failed attempt keeps its
     * own timings and reason, so the history stays honest about what happened.
     */
    private void scheduleRetryIfAttemptsRemain(JobExecution execution, Job job, Instant now) {
        int nextAttempt = execution.getAttempt() + 1;
        if (nextAttempt >= job.getMaxAttempts()) {
            if (job.getMaxAttempts() > 1) {
                log.warn("Job '{}' exhausted all {} attempts", job.getName(), job.getMaxAttempts());
            }
            return;
        }

        long backoffSeconds = (long) (job.getBackoffBaseSeconds()
                * Math.pow(2, execution.getAttempt()));
        // Jitter so a shared downstream outage does not produce a retry thundering
        // herd when many jobs fail at once.
        double jitter = 0.9 + Math.random() * 0.2;
        Instant runAt = now.plusSeconds(Math.max(1L, (long) (backoffSeconds * jitter)));

        boolean queued = claims.scheduleRetry(job.getId(), execution.getId(), runAt,
                nextAttempt, execution.getCorrelationId());
        if (queued) {
            log.info("Scheduled retry {} of {} for job '{}' at {}",
                    nextAttempt + 1, job.getMaxAttempts(), job.getName(), runAt);
        }
    }

    private String toJson(Map<String, Object> result) {
        if (result == null || result.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException ex) {
            log.warn("Could not serialise job result; storing an error marker instead", ex);
            return "{\"error\":\"result was not serialisable\"}";
        }
    }

    /** Graceful shutdown: let in-flight jobs finish rather than orphan their rows. */
    @PreDestroy
    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                log.warn("Worker {} still had jobs running at shutdown; their leases "
                        + "will expire and the reaper will reclaim them", identity.id());
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    /** The narrow view of the world a handler is given. */
    private final class WorkerJobContext implements JobContext {

        private final UUID executionId;
        private final UUID jobId;
        private final Object payload;

        private WorkerJobContext(UUID executionId, UUID jobId, Object payload) {
            this.executionId = executionId;
            this.jobId = jobId;
            this.payload = payload;
        }

        @Override
        public UUID executionId() {
            return executionId;
        }

        @Override
        public UUID jobId() {
            return jobId;
        }

        @Override
        public Object payload() {
            return payload;
        }

        @Override
        public boolean heartbeat(int progressPct) {
            Instant leaseExpiry = clock.instant().plusSeconds(properties.leaseDurationSeconds());
            return claims.heartbeat(executionId, identity.id(), leaseExpiry,
                    Math.clamp(progressPct, 0, 100));
        }

        @Override
        public boolean isCancelRequested() {
            return claims.isCancelRequested(executionId);
        }
    }
}
