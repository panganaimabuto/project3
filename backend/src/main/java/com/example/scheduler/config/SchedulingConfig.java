package com.example.scheduler.config;

import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on scheduling and the distributed lock behind it.
 *
 * <p>The lock is what makes {@code @Scheduled} safe to run on every replica: each
 * instance still ticks, but only the lock holder does the work. It is used for
 * the two jobs that must be single-writer -- materialising due runs and reaping
 * expired leases -- and deliberately not for claiming work, which is meant to
 * happen everywhere at once.
 */
@Configuration
@EnableScheduling
@EnableSchedulerLock(
        // A ceiling for any @SchedulerLock that does not set its own. Sized so a
        // stalled replica releases its grip in bounded time rather than blocking
        // the whole cluster until it is noticed.
        defaultLockAtMostFor = "PT2M")
public class SchedulingConfig {

    @Bean
    public LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(
                JdbcTemplateLockProvider.Configuration.builder()
                        .withJdbcTemplate(new org.springframework.jdbc.core.JdbcTemplate(dataSource))
                        .withTableName("shedlock")
                        // Compare lock times against the database clock, not each
                        // replica's. Two containers with drifting clocks would
                        // otherwise disagree about whether a lock had expired --
                        // which is exactly how duplicate scheduling starts.
                        .usingDbTime()
                        .build());
    }
}
