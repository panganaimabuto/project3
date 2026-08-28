package com.example.scheduler.job.app;

import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.common.ApiExceptions.ConflictException;
import com.example.scheduler.common.ApiExceptions.NotFoundException;
import com.example.scheduler.config.AppProperties;
import com.example.scheduler.job.api.JobDtos.CreateJobRequest;
import com.example.scheduler.job.api.JobDtos.UpdateJobRequest;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.job.domain.MisfirePolicy;
import com.example.scheduler.job.domain.ScheduleType;
import com.example.scheduler.job.infra.JobRepository;
import com.example.scheduler.scheduling.CronScheduleCalculator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Job lifecycle.
 *
 * <p>Role checks live here rather than only on the controller, so an internal
 * caller cannot reach a mutation by going round the web layer.
 */
@Service
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);
    private static final int UPCOMING_RUNS = 5;

    private final JobRepository jobs;
    private final JobPayloadValidator payloadValidator;
    private final CronScheduleCalculator scheduleCalculator;
    private final AppProperties appProperties;
    private final Clock clock;

    public JobService(JobRepository jobs,
                      JobPayloadValidator payloadValidator,
                      CronScheduleCalculator scheduleCalculator,
                      AppProperties appProperties,
                      Clock clock) {
        this.jobs = jobs;
        this.payloadValidator = payloadValidator;
        this.scheduleCalculator = scheduleCalculator;
        this.appProperties = appProperties;
        this.clock = clock;
    }

    /** An omitted timezone falls back to the configured default (CAT). */
    public String resolveTimezone(String requested) {
        return (requested == null || requested.isBlank())
                ? appProperties.defaultTimezone()
                : requested.trim();
    }

    @Transactional(readOnly = true)
    public Page<Job> search(Boolean enabled, JobType jobType, String q, Pageable pageable) {
        String needle = (q == null || q.isBlank()) ? null : q.trim();
        return jobs.search(enabled, jobType, needle, pageable);
    }

    @Transactional(readOnly = true)
    public Job get(UUID id) {
        return jobs.findLiveById(id)
                .orElseThrow(() -> new NotFoundException("No job with id " + id));
    }

    /** The next few fire times, computed here and never taken from a client. */
    public List<Instant> upcomingRuns(Job job) {
        if (!job.isEnabled()) {
            return List.of();
        }
        return scheduleCalculator.nextFireTimes(job.getScheduleType(), job.getCronExpression(),
                job.getTimezone(), job.getRunAt(), UPCOMING_RUNS);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public Job create(CreateJobRequest request, String actor) {
        Instant now = clock.instant();
        jobs.findLiveByName(request.name()).ifPresent(existing -> {
            throw new ConflictException("A job named '" + request.name() + "' already exists");
        });

        String timezone = resolveTimezone(request.timezone());
        validateSchedule(request.scheduleType(), request.cronExpression(),
                request.runAt(), timezone, now);
        payloadValidator.validate(request.jobType(), request.payload());

        Job job = new Job(actor, now);
        job.setName(request.name().trim());
        job.setDescription(request.description());
        job.setJobType(request.jobType());
        job.setPayload(request.payload());
        job.setScheduleType(request.scheduleType());
        job.setCronExpression(normaliseCron(request.scheduleType(), request.cronExpression()));
        job.setRunAt(request.scheduleType() == ScheduleType.ONE_OFF ? request.runAt() : null);
        job.setTimezone(timezone);
        job.setEnabled(request.enabled() == null || request.enabled());
        job.setMaxAttempts(Objects.requireNonNullElse(request.maxAttempts(), 1));
        job.setBackoffBaseSeconds(Objects.requireNonNullElse(request.backoffBaseSeconds(), 30));
        job.setMaxConcurrent(Objects.requireNonNullElse(request.maxConcurrent(), 1));
        job.setMisfirePolicy(Objects.requireNonNullElse(request.misfirePolicy(), MisfirePolicy.RUN_ONCE));
        job.setNextRunAt(job.isEnabled()
                ? scheduleCalculator.nextFireTime(job, now).orElse(null)
                : null);

        Job saved = jobs.save(job);
        log.info("Job created id={} name={} type={} schedule={} nextRunAt={} by={}",
                saved.getId(), saved.getName(), saved.getJobType(),
                saved.getScheduleType(), saved.getNextRunAt(), actor);
        return saved;
    }

    /**
     * Applies an update, rejecting a stale write.
     *
     * <p>The version check is explicit as well as declarative: JPA's {@code @Version}
     * would catch a concurrent flush, but comparing up front gives a clear 409 even
     * when the two writes do not overlap in time.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public Job update(UUID id, UpdateJobRequest request, String actor) {
        Instant now = clock.instant();
        Job job = get(id);

        if (job.getVersion() != request.version()) {
            throw new org.springframework.orm.ObjectOptimisticLockingFailureException(Job.class, id);
        }

        jobs.findLiveByName(request.name()).ifPresent(existing -> {
            if (!existing.getId().equals(id)) {
                throw new ConflictException("A job named '" + request.name() + "' already exists");
            }
        });

        String timezone = resolveTimezone(request.timezone());
        validateSchedule(request.scheduleType(), request.cronExpression(),
                request.runAt(), timezone, now);
        payloadValidator.validate(job.getJobType(), request.payload());

        job.setName(request.name().trim());
        job.setDescription(request.description());
        job.setPayload(request.payload());
        job.setScheduleType(request.scheduleType());
        job.setCronExpression(normaliseCron(request.scheduleType(), request.cronExpression()));
        job.setRunAt(request.scheduleType() == ScheduleType.ONE_OFF ? request.runAt() : null);
        job.setTimezone(timezone);
        job.setMaxAttempts(Objects.requireNonNullElse(request.maxAttempts(), job.getMaxAttempts()));
        job.setBackoffBaseSeconds(
                Objects.requireNonNullElse(request.backoffBaseSeconds(), job.getBackoffBaseSeconds()));
        job.setMaxConcurrent(Objects.requireNonNullElse(request.maxConcurrent(), job.getMaxConcurrent()));
        job.setMisfirePolicy(Objects.requireNonNullElse(request.misfirePolicy(), job.getMisfirePolicy()));
        job.setNextRunAt(job.isEnabled()
                ? scheduleCalculator.nextFireTime(job, now).orElse(null)
                : null);
        job.touch(now);

        log.info("Job updated id={} nextRunAt={} by={}", id, job.getNextRunAt(), actor);
        return job;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public Job setEnabled(UUID id, boolean enabled, String actor) {
        Instant now = clock.instant();
        Job job = get(id);
        job.setEnabled(enabled);
        // Re-anchor on enable so a job disabled for a week does not wake up owing
        // a backlog of fire times.
        job.setNextRunAt(enabled ? scheduleCalculator.nextFireTime(job, now).orElse(null) : null);
        job.touch(now);
        log.info("Job {} id={} nextRunAt={} by={}", enabled ? "enabled" : "disabled",
                id, job.getNextRunAt(), actor);
        return job;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public void delete(UUID id, String actor) {
        Job job = get(id);
        job.softDelete(clock.instant());
        log.info("Job soft-deleted id={} by={}. Execution history retained.", id, actor);
    }

    /** Shared by job writes and by the AI proposal validator. */
    public void validateSchedule(ScheduleType scheduleType, String cronExpression,
                                 Instant runAt, String timezone, Instant now) {
        ZoneId zone = scheduleCalculator.parseZone(timezone);

        switch (scheduleType) {
            case RECURRING -> {
                var cron = scheduleCalculator.parseCron(cronExpression);
                scheduleCalculator.assertNotTooFrequent(cron, zone);
                if (runAt != null) {
                    throw new BadRequestException("runAt must be null for a RECURRING job");
                }
            }
            case ONE_OFF -> {
                if (runAt == null) {
                    throw new BadRequestException("runAt is required for a ONE_OFF job");
                }
                if (cronExpression != null && !cronExpression.isBlank()) {
                    throw new BadRequestException("cronExpression must be null for a ONE_OFF job");
                }
                if (runAt.isBefore(now)) {
                    throw new BadRequestException("runAt must be in the future");
                }
            }
        }
    }

    private String normaliseCron(ScheduleType scheduleType, String cron) {
        return scheduleType == ScheduleType.RECURRING ? cron.trim() : null;
    }
}
