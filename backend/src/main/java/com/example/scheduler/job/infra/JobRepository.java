package com.example.scheduler.job.infra;

import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JobRepository extends JpaRepository<Job, UUID> {

    /** Soft-deleted jobs are invisible to every read path. */
    @Query("SELECT j FROM Job j WHERE j.id = :id AND j.deletedAt IS NULL")
    Optional<Job> findLiveById(@Param("id") UUID id);

    @Query("SELECT j FROM Job j WHERE j.name = :name AND j.deletedAt IS NULL")
    Optional<Job> findLiveByName(@Param("name") String name);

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
