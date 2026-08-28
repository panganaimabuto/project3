package com.example.scheduler.config;

import com.example.scheduler.auth.Role;
import com.example.scheduler.auth.User;
import com.example.scheduler.auth.UserRepository;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.job.domain.MisfirePolicy;
import com.example.scheduler.job.domain.ScheduleType;
import com.example.scheduler.job.infra.JobRepository;
import com.example.scheduler.scheduling.CronScheduleCalculator;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seeds demo accounts, business data and a few jobs under the {@code demo} profile.
 *
 * <p>Idempotent: safe to run on every boot. Passwords come from the environment,
 * never from a committed file.
 */
@Component
@Profile("demo")
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);
    private static final int SAMPLE_ORDER_COUNT = 500;

    private final UserRepository users;
    private final JobRepository jobs;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbc;
    private final CronScheduleCalculator scheduleCalculator;
    private final Clock clock;
    private final DemoProperties properties;

    public DemoDataSeeder(UserRepository users, JobRepository jobs, PasswordEncoder passwordEncoder,
                          JdbcTemplate jdbc, CronScheduleCalculator scheduleCalculator,
                          Clock clock, DemoProperties properties) {
        this.users = users;
        this.jobs = jobs;
        this.passwordEncoder = passwordEncoder;
        this.jdbc = jdbc;
        this.scheduleCalculator = scheduleCalculator;
        this.clock = clock;
        this.properties = properties;
    }

    /**
     * Advisory lock key for seeding. Arbitrary but fixed; it only has to be
     * distinct from any other advisory lock this application takes.
     */
    private static final long SEED_LOCK_KEY = 4_913_002_001L;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // Every replica runs this at boot. Without a lock, two of them check for
        // the 'admin' user, both find nothing, and both insert -- one wins and
        // the other dies on uq_users_username, taking the whole application down
        // with it. Idempotent-on-rerun is not the same as safe-under-concurrency,
        // and this project exists to take that distinction seriously.
        //
        // A transaction-scoped Postgres advisory lock serialises the seed and is
        // released automatically on commit or rollback. The losing replica simply
        // waits, then finds the data already present and does nothing.
        jdbc.execute("SELECT pg_advisory_xact_lock(" + SEED_LOCK_KEY + ")");

        seedUsers();
        seedSampleOrders();
        seedJobs();
    }

    private void seedUsers() {
        Instant now = clock.instant();
        if (users.findByUsername("admin").isEmpty()) {
            users.save(new User("admin",
                    passwordEncoder.encode(properties.adminPassword()), Role.ADMIN, now));
            log.info("Seeded demo user 'admin' with role ADMIN");
        }
        if (users.findByUsername("viewer").isEmpty()) {
            users.save(new User("viewer",
                    passwordEncoder.encode(properties.viewerPassword()), Role.VIEWER, now));
            log.info("Seeded demo user 'viewer' with role VIEWER");
        }
    }

    private void seedSampleOrders() {
        Integer existing = jdbc.queryForObject("SELECT count(*) FROM sample_orders", Integer.class);
        if (existing != null && existing > 0) {
            return;
        }
        // Fixed seed: DATA_SUMMARY results are then reproducible across reviewers.
        Random random = new Random(42);
        String[] regions = {"Harare", "Bulawayo", "Mutare", "Gweru"};
        String[] statuses = {"PLACED", "SHIPPED", "DELIVERED", "CANCELLED"};
        LocalDate start = LocalDate.now(clock).minusDays(90);

        List<Object[]> batch = new java.util.ArrayList<>(SAMPLE_ORDER_COUNT);
        for (int i = 0; i < SAMPLE_ORDER_COUNT; i++) {
            batch.add(new Object[]{
                    "ORD-%05d".formatted(i),
                    regions[random.nextInt(regions.length)],
                    statuses[random.nextInt(statuses.length)],
                    BigDecimal.valueOf(random.nextInt(500_00) / 100.0),
                    java.sql.Timestamp.from(
                            start.plusDays(random.nextInt(90)).atStartOfDay(java.time.ZoneOffset.UTC)
                                    .plusMinutes(random.nextInt(1440)).toInstant())
            });
        }
        jdbc.batchUpdate(
                "INSERT INTO sample_orders (order_ref, region, status, amount, placed_at) "
                        + "VALUES (?, ?, ?, ?, ?)", batch);
        log.info("Seeded {} sample_orders rows for DATA_SUMMARY to aggregate", SAMPLE_ORDER_COUNT);
    }

    private void seedJobs() {
        Instant now = clock.instant();

        // Fires often, so a reviewer sees the console move without waiting.
        demoJob("Heartbeat check", "Short delayed task; fires every two minutes so the "
                        + "console visibly progresses during a demo.",
                JobType.DELAYED_TASK,
                Map.of("durationSeconds", 12, "steps", 6),
                ScheduleType.RECURRING, "0 */2 * * * *", null, Job.DEFAULT_TIMEZONE, true, 1, now);

        // The scenario from the brief, verbatim.
        demoJob("Daily reconciliation report",
                "Every weekday at 18:30 CAT. This is the schedule the AI "
                        + "assistant is asked to produce in the demo.",
                JobType.DATA_SUMMARY,
                Map.of("from", LocalDate.now(clock).minusDays(30).toString(),
                        "to", LocalDate.now(clock).toString(),
                        "groupBy", "region"),
                ScheduleType.RECURRING, "0 30 18 * * MON-FRI", null, "Africa/Harare", true, 1, now);

        // Always fails, at step 3 of 5. One click to the failure path.
        demoJob("Nightly export (known failure)",
                "Deliberately fails part-way through, to demonstrate the failure path, "
                        + "the recorded failure reason and the retry policy.",
                JobType.DELAYED_TASK,
                Map.of("durationSeconds", 10, "steps", 5, "failAtStep", 3),
                ScheduleType.RECURRING, "0 0 2 * * *", null, Job.DEFAULT_TIMEZONE, true, 3, now);

        // One-off, disabled, so the list shows a job with no next run.
        demoJob("One-off backfill",
                "A single scheduled run. Disabled, so the list shows a job with no next run.",
                JobType.DATA_SUMMARY,
                Map.of("from", LocalDate.now(clock).minusDays(7).toString(),
                        "to", LocalDate.now(clock).toString(),
                        "groupBy", "status"),
                ScheduleType.ONE_OFF, null, now.plus(7, ChronoUnit.DAYS), Job.DEFAULT_TIMEZONE, false, 1, now);
    }

    private void demoJob(String name, String description, JobType type, Map<String, Object> payload,
                         ScheduleType scheduleType, String cron, Instant runAt, String timezone,
                         boolean enabled, int maxAttempts, Instant now) {
        if (jobs.findLiveByName(name).isPresent()) {
            return;
        }
        Job job = new Job("system:seed", now);
        job.setName(name);
        job.setDescription(description);
        job.setJobType(type);
        job.setPayload(new java.util.HashMap<>(payload));
        job.setScheduleType(scheduleType);
        job.setCronExpression(cron);
        job.setRunAt(runAt);
        job.setTimezone(timezone);
        job.setEnabled(enabled);
        job.setMaxAttempts(maxAttempts);
        job.setMisfirePolicy(MisfirePolicy.RUN_ONCE);
        job.setNextRunAt(enabled ? scheduleCalculator.nextFireTime(job, now).orElse(null) : null);
        jobs.save(job);
        log.info("Seeded demo job '{}' nextRunAt={}", name, job.getNextRunAt());
    }
}
