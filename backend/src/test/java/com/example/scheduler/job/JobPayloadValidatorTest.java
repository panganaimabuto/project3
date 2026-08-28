package com.example.scheduler.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.scheduler.common.ApiExceptions.BadRequestException;
import com.example.scheduler.execution.payload.DataSummaryPayload;
import com.example.scheduler.execution.payload.DelayedTaskPayload;
import com.example.scheduler.job.app.JobPayloadValidator;
import com.example.scheduler.job.domain.JobType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Job payloads are free-form {@code jsonb} in the database but strictly typed at
 * the API boundary. Nothing untyped may reach a handler.
 */
class JobPayloadValidatorTest {

    private final Validator validator =
            Validation.buildDefaultValidatorFactory().getValidator();
    private final ObjectMapper objectMapper =
            new ObjectMapper().registerModule(new JavaTimeModule());
    private final JobPayloadValidator subject =
            new JobPayloadValidator(objectMapper, validator);

    @Test
    void bindsAValidDelayedTaskPayload() {
        Object bound = subject.validate(JobType.DELAYED_TASK,
                Map.of("durationSeconds", 30, "steps", 5));

        assertThat(bound).isInstanceOf(DelayedTaskPayload.class);
        assertThat(((DelayedTaskPayload) bound).steps()).isEqualTo(5);
    }

    @Test
    void bindsAValidDataSummaryPayload() {
        Object bound = subject.validate(JobType.DATA_SUMMARY,
                Map.of("from", "2026-01-01", "to", "2026-01-31", "groupBy", "region"));

        assertThat(bound).isInstanceOf(DataSummaryPayload.class);
        assertThat(((DataSummaryPayload) bound).groupBy()).isEqualTo("region");
    }

    @Test
    void rejectsDurationBeyondTheCapSoAWorkerCannotBePinnedIndefinitely() {
        assertThatThrownBy(() -> subject.validate(JobType.DELAYED_TASK,
                Map.of("durationSeconds", 99_999, "steps", 5)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("durationSeconds");
    }

    @Test
    void rejectsMissingRequiredField() {
        assertThatThrownBy(() -> subject.validate(JobType.DELAYED_TASK, Map.of("steps", 5)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("durationSeconds");
    }

    @Test
    void rejectsGroupByOutsideTheAllowedSet() {
        // groupBy is mapped to a column name in code and never interpolated into
        // SQL, but it is still constrained at the boundary.
        assertThatThrownBy(() -> subject.validate(JobType.DATA_SUMMARY,
                Map.of("from", "2026-01-01", "to", "2026-01-31",
                        "groupBy", "region; DROP TABLE jobs")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("groupBy");
    }

    @Test
    void rejectsInvertedDateRange() {
        assertThatThrownBy(() -> subject.validate(JobType.DATA_SUMMARY,
                Map.of("from", "2026-02-01", "to", "2026-01-01", "groupBy", "day")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("must not be after");
    }

    @Test
    void rejectsFailureStepBeyondTheStepCount() {
        assertThatThrownBy(() -> subject.validate(JobType.DELAYED_TASK,
                Map.of("durationSeconds", 10, "steps", 3, "failAtStep", 9)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("failAtStep");
    }

    @Test
    void rejectsAPayloadShapedForADifferentJobType() {
        assertThatThrownBy(() -> subject.validate(JobType.DATA_SUMMARY,
                Map.of("durationSeconds", 10, "steps", 3)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void toleratesAnEmptyPayloadByReportingEveryMissingField() {
        assertThatThrownBy(() -> subject.validate(JobType.DELAYED_TASK, new HashMap<>()))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("durationSeconds")
                .hasMessageContaining("steps");
    }

    @Test
    void allowsTheOptionalFailureStepToBeAbsent() {
        assertThatCode(() -> subject.validate(JobType.DELAYED_TASK,
                Map.of("durationSeconds", 10, "steps", 3)))
                .doesNotThrowAnyException();
    }
}
