package com.example.scheduler.job.infra;

import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.domain.JobExecution;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JobExecutionRepository extends JpaRepository<JobExecution, UUID> {

    @Query("""
            SELECT e FROM JobExecution e JOIN FETCH e.job
            WHERE (:jobId IS NULL OR e.job.id = :jobId)
              AND (:status IS NULL OR e.status = :status)
              AND (:from IS NULL OR e.scheduledFor >= :from)
              AND (:to IS NULL OR e.scheduledFor <= :to)
            """)
    Page<JobExecution> search(@Param("jobId") UUID jobId,
                              @Param("status") ExecutionStatus status,
                              @Param("from") Instant from,
                              @Param("to") Instant to,
                              Pageable pageable);

    @Query("SELECT e FROM JobExecution e JOIN FETCH e.job WHERE e.id = :id")
    Optional<JobExecution> findByIdWithJob(@Param("id") UUID id);

    /** Drives the scheduler-lag gauge: how far behind the oldest unclaimed work is. */
    @Query("SELECT MIN(e.scheduledFor) FROM JobExecution e WHERE e.status = 'PENDING'")
    Optional<Instant> oldestPendingScheduledFor();

    long countByStatus(ExecutionStatus status);

    /** Average duration over completed runs only; in-flight work has no duration yet. */
    @Query("SELECT AVG(e.durationMs) FROM JobExecution e WHERE e.durationMs IS NOT NULL")
    Optional<Double> averageDurationMs();
}
