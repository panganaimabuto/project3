package com.example.scheduler.execution.payload;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Payload for {@code DELAYED_TASK}.
 *
 * <p>Bounded on every axis: an operator cannot pin a worker indefinitely.
 * {@code failAtStep} exists so the failure path is one click away in a demo.
 */
public record DelayedTaskPayload(
        @NotNull @Min(1) @Max(300) Integer durationSeconds,
        @NotNull @Min(1) @Max(100) Integer steps,
        @Min(1) @Max(100) Integer failAtStep) {
}
