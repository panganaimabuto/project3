package com.example.scheduler.job.infra;

import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.domain.JobExecution;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;

/**
 * Dynamic filters for the execution feed.
 *
 * <p>Written as predicates rather than as a single JPQL string with
 * {@code (:param IS NULL OR column = :param)} clauses, for two reasons.
 *
 * <p>The first is correctness: PostgreSQL cannot infer the type of a null bind
 * parameter in that position and fails the whole statement with
 * {@code 42P18 could not determine data type of parameter}. That is not
 * hypothetical -- the unfiltered feed returned a 500 until this replaced it.
 *
 * <p>The second is that the generated SQL is better. A filter that was not
 * supplied contributes no clause at all, so the planner sees a query it can
 * satisfy from {@code idx_exec_status_time} instead of one wrapped in
 * {@code OR NULL} tests that suppress index use.
 */
public final class ExecutionSpecifications {

    private ExecutionSpecifications() {
    }

    public static Specification<JobExecution> filter(UUID jobId, ExecutionStatus status,
                                                     Instant from, Instant to) {
        return (root, query, cb) -> {
            // The job is always rendered alongside its execution, so fetch it in
            // one round trip -- but never on the count query, which selects a
            // scalar and would reject the join.
            if (query != null && query.getResultType() != Long.class
                    && query.getResultType() != long.class) {
                root.fetch("job", JoinType.INNER);
            }

            List<Predicate> predicates = new ArrayList<>(4);
            if (jobId != null) {
                predicates.add(cb.equal(root.get("job").get("id"), jobId));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            // Both bounds are inclusive, matching what the console's date filters
            // present to an operator.
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("scheduledFor"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("scheduledFor"), to));
            }

            return predicates.isEmpty() ? cb.conjunction() : cb.and(predicates.toArray(Predicate[]::new));
        };
    }
}
