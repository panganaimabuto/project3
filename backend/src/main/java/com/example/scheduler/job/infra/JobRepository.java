package com.example.scheduler.job.infra;

import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JobRepository extends JpaRepository<Job, UUID> {

    /** Soft-deleted jobs are invisible to every read path. */
    @Query("SELECT j FROM Job j WHERE j.id = :id AND j.deletedAt IS NULL")
    Optional<Job> findLiveById(@Param("id") UUID id);

    @Query("SELECT j FROM Job j WHERE j.name = :name AND j.deletedAt IS NULL")
    Optional<Job> findLiveByName(@Param("name") String name);

    /**
     * Jobs whose next fire time has arrived.
     *
     * <p>A pessimistic write lock is held for the few milliseconds it takes to
     * advance next_run_at. ShedLock already makes this single-writer; the lock is
     * defence in depth for the case where it is not.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "0"))
    @Query("""
            SELECT j FROM Job j
            WHERE j.enabled = TRUE
              AND j.deletedAt IS NULL
              AND j.nextRunAt IS NOT NULL
              AND j.nextRunAt <= :now
            ORDER BY j.nextRunAt
            """)
    List<Job> findDueForUpdate(@Param("now") Instant now, Pageable pageable);

    default List<Job> findDue(Instant now, int limit) {
        return findDueForUpdate(now, PageRequest.of(0, limit));
    }

    @Query("""
            SELECT j FROM Job j
            WHERE j.deletedAt IS NULL
              AND (:enabled IS NULL OR j.enabled = :enabled)
              AND (:jobType IS NULL OR j.jobType = :jobType)
              AND (:q IS NULL OR LOWER(j.name) LIKE LOWER(CONCAT('%', CAST(:q AS string), '%')))
            """)
    Page<Job> search(@Param("enabled") Boolean enabled,
                     @Param("jobType") JobType jobType,
                     @Param("q") String q,
                     Pageable pageable);
}
