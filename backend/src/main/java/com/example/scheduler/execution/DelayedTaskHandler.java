package com.example.scheduler.execution;

import com.example.scheduler.execution.payload.DelayedTaskPayload;
import com.example.scheduler.job.domain.JobType;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Sleeps in observable steps.
 *
 * <p>This is the handler that makes "running jobs visibly progress" real: it
 * heartbeats and reports a percentage between steps, so the console shows a bar
 * moving rather than a row that flips from PENDING to SUCCESS. It also gives the
 * demo a one-click failure path via {@code failAtStep}, and it is where
 * cooperative cancellation is actually exercised.
 *
 * <p>Idempotent by construction: it changes nothing outside its own execution row,
 * so the at-least-once guarantee costs nothing here.
 */
@Component
public final class DelayedTaskHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(DelayedTaskHandler.class);

    @Override
    public JobType type() {
        return JobType.DELAYED_TASK;
    }

    @Override
    public Map<String, Object> execute(JobContext context) throws InterruptedException {
        DelayedTaskPayload payload = (DelayedTaskPayload) context.payload();
        int steps = payload.steps();
        long millisPerStep = Math.max(1L, payload.durationSeconds() * 1000L / steps);

        for (int step = 1; step <= steps; step++) {
            context.checkCancelled();

            Thread.sleep(millisPerStep);

            if (payload.failAtStep() != null && payload.failAtStep() == step) {
                // A deliberate, reproducible failure so the failure path can be
                // demonstrated without breaking something real.
                throw new IllegalStateException(
                        "Simulated failure at step " + step + " of " + steps
                                + " (configured via payload.failAtStep)");
            }

            int progress = (int) Math.round(step * 100.0 / steps);
            if (!context.heartbeat(progress)) {
                // We no longer own this execution. Stop rather than do work that
                // nobody will record.
                throw new JobCancelledException(
                        "Lost the execution lease at step " + step + "; another "
                                + "worker or the reaper has taken this run");
            }
            log.debug("DELAYED_TASK execution={} step={}/{} progress={}%",
                    context.executionId(), step, steps, progress);
        }

        return new LinkedHashMap<>(Map.of(
                "stepsCompleted", steps,
                "totalDurationSeconds", payload.durationSeconds()));
    }
}
