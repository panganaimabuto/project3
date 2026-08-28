package com.example.scheduler.execution;

import com.example.scheduler.execution.payload.DataSummaryPayload;
import com.example.scheduler.job.domain.JobType;
import java.sql.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Aggregates sample_orders over a window.
 *
 * <p>Real database work, deterministic, and idempotent: a pure read plus a write
 * to its own execution row. That is what makes the scheduler's at-least-once
 * guarantee safe here -- running it twice produces the same answer twice.
 *
 * <p>{@code groupBy} arrives constrained to three values and is mapped to a
 * column name through a switch. No part of the payload is ever concatenated into
 * SQL, and the date window is bound as parameters.
 */
@Component
public final class DataSummaryHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(DataSummaryHandler.class);

    private final JdbcTemplate jdbc;

    public DataSummaryHandler(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public JobType type() {
        return JobType.DATA_SUMMARY;
    }

    @Override
    public Map<String, Object> execute(JobContext context) {
        DataSummaryPayload payload = (DataSummaryPayload) context.payload();
        context.checkCancelled();

        // The only place the payload influences SQL, and it does so by selecting
        // a fixed expression rather than by supplying text.
        String groupExpression = switch (payload.groupBy()) {
            case "day" -> "to_char(placed_at, 'YYYY-MM-DD')";
            case "status" -> "status";
            case "region" -> "region";
            default -> throw new IllegalArgumentException(
                    "Unsupported groupBy: " + payload.groupBy());
        };

        String sql = """
                SELECT %s AS bucket,
                       count(*)      AS order_count,
                       sum(amount)   AS total_amount,
                       avg(amount)   AS average_amount
                  FROM sample_orders
                 WHERE placed_at >= ? AND placed_at < ?
                 GROUP BY 1
                 ORDER BY 1
                """.formatted(groupExpression);

        List<Map<String, Object>> rows = jdbc.queryForList(sql,
                Date.valueOf(payload.from()),
                // Exclusive upper bound on the day after 'to', so the window
                // includes every order placed on the 'to' date itself.
                Date.valueOf(payload.to().plusDays(1)));

        context.heartbeat(90);

        long totalOrders = rows.stream()
                .mapToLong(r -> ((Number) r.get("order_count")).longValue())
                .sum();

        log.info("DATA_SUMMARY execution={} groupBy={} buckets={} orders={}",
                context.executionId(), payload.groupBy(), rows.size(), totalOrders);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("groupBy", payload.groupBy());
        result.put("from", payload.from().toString());
        result.put("to", payload.to().toString());
        result.put("bucketCount", rows.size());
        result.put("totalOrders", totalOrders);
        result.put("buckets", rows);
        return result;
    }
}
