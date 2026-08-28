package com.example.scheduler.job.app;

import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.execution.payload.DataSummaryPayload;
import com.example.scheduler.execution.payload.DelayedTaskPayload;
import com.example.scheduler.job.domain.JobType;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Binds a job's free-form JSON payload to the typed record for its job type and
 * validates it.
 *
 * <p>The payload column is {@code jsonb}, but nothing untyped ever reaches a
 * handler: an unknown job type or an unbindable payload is rejected at the API
 * boundary, before persistence.
 */
@Component
public class JobPayloadValidator {

    private final ObjectMapper objectMapper;
    private final Validator validator;

    public JobPayloadValidator(ObjectMapper objectMapper, Validator validator) {
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    /** Returns the bound payload, or throws with a message naming the bad fields. */
    public Object validate(JobType jobType, Map<String, Object> payload) {
        Class<?> target = switch (jobType) {
            case DELAYED_TASK -> DelayedTaskPayload.class;
            case DATA_SUMMARY -> DataSummaryPayload.class;
        };

        Object bound;
        try {
            bound = objectMapper.convertValue(payload == null ? Map.of() : payload, target);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(
                    "payload does not match the shape required by job type " + jobType + ": "
                            + rootMessage(ex));
        }

        Set<ConstraintViolation<Object>> violations = validator.validate(bound);
        if (!violations.isEmpty()) {
            String detail = violations.stream()
                    .map(v -> "payload." + v.getPropertyPath() + " " + v.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; "));
            throw new BadRequestException(detail);
        }

        if (bound instanceof DataSummaryPayload d && d.from().isAfter(d.to())) {
            throw new BadRequestException("payload.from must not be after payload.to");
        }
        if (bound instanceof DelayedTaskPayload t
                && t.failAtStep() != null && t.failAtStep() > t.steps()) {
            throw new BadRequestException("payload.failAtStep must not exceed payload.steps");
        }
        return bound;
    }

    private String rootMessage(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage();
    }
}
