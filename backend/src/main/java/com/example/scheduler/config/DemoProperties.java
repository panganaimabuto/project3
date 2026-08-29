package com.example.scheduler.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Demo account passwords, supplied by the environment under the demo profile. */
@ConfigurationProperties(prefix = "app.demo")
public record DemoProperties(String adminPassword, String viewerPassword) {

    /**
     * Trims surrounding whitespace from both passwords.
     *
     * <p>A .env file saved by a Windows editor uses CRLF, and the carriage
     * return can survive into the value. The seeder would then BCrypt
     * "admin123\r" while the operator types "admin123", and every login fails
     * with correct credentials -- a failure that looks like a wrong password and
     * is invisible in the logs. Nobody's password legitimately begins or ends
     * with whitespace, so trimming costs nothing and removes the whole class.
     */
    public DemoProperties {
        adminPassword = adminPassword == null ? null : adminPassword.strip();
        viewerPassword = viewerPassword == null ? null : viewerPassword.strip();
    }
}
