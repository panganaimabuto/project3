package com.example.scheduler.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Demo account passwords, supplied by the environment under the demo profile. */
@ConfigurationProperties(prefix = "app.demo")
public record DemoProperties(String adminPassword, String viewerPassword) {
}
