package com.example.scheduler.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * A single injectable Clock, always UTC.
 *
 * <p>Nothing in this codebase calls {@code Instant.now()} inline. Every temporal
 * decision goes through this bean, which is what makes DST and misfire behaviour
 * unit-testable without waiting for October.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
