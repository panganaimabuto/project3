package com.example.scheduler.job.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One attempted run of a job.
 *
 * <p>Rows are created before any worker touches them, which is what makes
 * duplicate prevention a database invariant rather than a race: the partial
 * unique index on {@code (job_id, scheduled_for, attempt)} rejects a second row
 * for the same logical fire time.
 *
 * <p>Status transitions are written as guarded SQL updates rather than through
 * this entity, so two workers cannot both believe they won.
 */
@Entity
@Table(name = "job_executions")
public class JobExecution {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_id", nullable = false, updatable = false)
    private Job job;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ExecutionStatus status = ExecutionStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false)
    private TriggerType triggerType = TriggerType.SCHEDULED;

    @Column(name = "scheduled_for", nullable = false)
    private Instant scheduledFor;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "attempt", nullable = false)
    private int attempt;

    @Column(name = "parent_execution_id")
    private UUID parentExecutionId;

    @Column(name = "worker_id")
    private String workerId;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "cancel_requested", nullable = false)
    private boolean cancelRequested;

    @Column(name = "progress_pct", nullable = false)
    private int progressPct;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result_json", columnDefinition = "jsonb")
    private Map<String, Object> resultJson;

    @Column(name = "failure_type")
    private String failureType;

    @Column(name = "failure_reason")
    private String failureReason;

    @Column(name = "correlation_id")
    private String correlationId;

    @Column(name = "triggered_by")
    private String triggeredBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected JobExecution() {
        // JPA
    }

    public JobExecution(Job job, TriggerType triggerType, Instant scheduledFor,
                        int attempt, String triggeredBy, String correlationId, Instant now) {
        this.job = job;
        this.triggerType = triggerType;
        this.scheduledFor = scheduledFor;
        this.attempt = attempt;
        this.triggeredBy = triggeredBy;
        this.correlationId = correlationId;
        this.createdAt = now;
    }

    public UUID getId() {
        return id;
    }

    public Job getJob() {
        return job;
    }

    public ExecutionStatus getStatus() {
        return status;
    }

    public TriggerType getTriggerType() {
        return triggerType;
    }

    public Instant getScheduledFor() {
        return scheduledFor;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public int getAttempt() {
        return attempt;
    }

    public UUID getParentExecutionId() {
        return parentExecutionId;
    }

    public void setParentExecutionId(UUID parentExecutionId) {
        this.parentExecutionId = parentExecutionId;
    }

    public String getWorkerId() {
        return workerId;
    }

    public Instant getLeaseExpiresAt() {
        return leaseExpiresAt;
    }

    public boolean isCancelRequested() {
        return cancelRequested;
    }

    public int getProgressPct() {
        return progressPct;
    }

    public Map<String, Object> getResultJson() {
        return resultJson;
    }

    public String getFailureType() {
        return failureType;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public String getTriggeredBy() {
        return triggeredBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
