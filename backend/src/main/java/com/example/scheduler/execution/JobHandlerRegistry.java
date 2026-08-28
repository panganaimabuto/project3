package com.example.scheduler.execution;

import com.example.scheduler.job.domain.JobType;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Maps a job type to its handler at startup, and fails fast if any type has no
 * implementation.
 *
 * <p>Failing at boot rather than at execution time matters: a job type with no
 * handler would otherwise sit in the schema looking runnable and fail only when
 * an operator triggered it, at 2am.
 */
@Component
public class JobHandlerRegistry {

    private final Map<JobType, JobHandler> handlers = new EnumMap<>(JobType.class);

    public JobHandlerRegistry(List<JobHandler> discovered) {
        for (JobHandler handler : discovered) {
            JobHandler previous = handlers.put(handler.type(), handler);
            if (previous != null) {
                throw new IllegalStateException(
                        "Two handlers registered for job type " + handler.type());
            }
        }
        for (JobType type : JobType.values()) {
            if (!handlers.containsKey(type)) {
                throw new IllegalStateException(
                        "No handler registered for job type " + type
                                + ". Every JobType must have exactly one JobHandler.");
            }
        }
    }

    public JobHandler get(JobType type) {
        JobHandler handler = handlers.get(type);
        if (handler == null) {
            throw new IllegalStateException("No handler for job type " + type);
        }
        return handler;
    }
}
