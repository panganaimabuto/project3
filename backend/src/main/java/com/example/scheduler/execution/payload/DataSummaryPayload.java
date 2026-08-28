package com.example.scheduler.execution.payload;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;

/**
 * Payload for {@code DATA_SUMMARY}: aggregate sample_orders over a window.
 *
 * <p>{@code groupBy} is constrained to a fixed set and mapped to a column name in
 * code -- it is never interpolated into SQL.
 */
public record DataSummaryPayload(
        @NotNull LocalDate from,
        @NotNull LocalDate to,
        @NotNull @Pattern(regexp = "day|status|region",
                message = "must be one of: day, status, region") String groupBy) {
}
