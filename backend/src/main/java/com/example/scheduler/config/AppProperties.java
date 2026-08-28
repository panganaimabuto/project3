package com.example.scheduler.config;

import com.example.scheduler.job.domain.Job;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Application-wide defaults.
 *
 * <p>{@code defaultTimezone} is the zone in which cron fields are interpreted when
 * a job does not name one, and the zone the console renders times in. It is
 * {@code Africa/Harare} (CAT, UTC+2) because that is where the operators are.
 *
 * <p>This does not change storage: every instant in the database is UTC, the JVM
 * runs with {@code -Duser.timezone=UTC}, and containers set {@code TZ=UTC}. Only
 * the interpretation and display layers are CAT.
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(String defaultTimezone) {

    public AppProperties {
        if (defaultTimezone == null || defaultTimezone.isBlank()) {
            defaultTimezone = Job.DEFAULT_TIMEZONE;
        }
    }
}
