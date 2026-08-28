package com.example.scheduler.scheduling;

import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.infra.JobExecutionRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * The numbers an operator would actually page on.
 *
 * <p>The important one is {@code scheduler_lag_seconds}: how far behind the oldest
 * unclaimed execution is. Counts of successes and failures tell you what already
 * happened; lag tells you the scheduler is falling behind while it is still
 * happening. Sustained growth means workers cannot keep up.
 */
@Component
public class SchedulerMetrics {

    private final MeterRegistry registry;
    private final JobExecutionRepository executions;
    private final Clock clock;
    private final AtomicLong materializedLastTick = new AtomicLong();

    public SchedulerMetrics(MeterRegistry registry, JobExecutionRepository executions, Clock clock) {
        this.registry = registry;
        this.executions = executions;
        this.clock = clock;

        registry.gauge("scheduler.lag.seconds", this, SchedulerMetrics::currentLagSeconds);
        registry.gauge("scheduler.executions.pending", this,
                m -> m.executions.countByStatus(ExecutionStatus.PENDING));
        registry.gauge("scheduler.executions.running", this,
                m -> m.executions.countByStatus(ExecutionStatus.RUNNING));
        registry.gauge("scheduler.materializer.last_tick_created", materializedLastTick,
                AtomicLong::get);
    }

    /** Seconds between now and the oldest execution still waiting to be claimed. */
    public double currentLagSeconds() {
        return executions.oldestPendingScheduledFor()
                .map(oldest -> Math.max(0d,
                        Duration.between(oldest, clock.instant()).toMillis() / 1000d))
                .orElse(0d);
    }

    public void recordMaterializerTick(int created) {
        materializedLastTick.set(created);
    }

    public void recordClaimLatency(Instant scheduledFor, Instant claimedAt) {
        Timer.builder("scheduler.claim.latency")
                .description("Time between a run becoming due and a worker claiming it")
                .register(registry)
                .record(Duration.between(scheduledFor, claimedAt).toMillis(), TimeUnit.MILLISECONDS);
    }

    public void recordExecution(String jobType, ExecutionStatus status, long durationMs) {
        Counter.builder("scheduler.executions.total")
                .tag("job_type", jobType)
                .tag("status", status.name())
                .register(registry)
                .increment();

        Timer.builder("scheduler.execution.duration")
                .tag("job_type", jobType)
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry)
                .record(durationMs, TimeUnit.MILLISECONDS);
    }

    public void recordLeaseExpired() {
        registry.counter("scheduler.leases.expired").increment();
    }
}
