package com.example.scheduler.auth;

/** ADMIN may mutate jobs and trigger runs. VIEWER is strictly read-only. */
public enum Role {
    ADMIN,
    VIEWER
}
