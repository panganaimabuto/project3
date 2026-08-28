package com.example.scheduler.ai.tools;

import com.example.scheduler.job.api.ExecutionDtos.ExecutionResponse;
import com.example.scheduler.job.api.JobDtos.JobResponse;
import com.example.scheduler.job.app.ExecutionService;
import com.example.scheduler.job.app.JobService;
import com.example.scheduler.job.domain.ExecutionStatus;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.scheduling.CronScheduleCalculator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

/**
 * The tools that only look.
 *
 * <p>These run for real inside the chat loop, because the worst a wrong call can
 * do is fetch data the caller could already read. Each one goes through the same
 * service the REST controllers use, so a VIEWER asking the assistant about jobs
 * sees exactly what the jobs page would show them -- no more.
 *
 * <p>Results are trimmed before they go back to the model. Feeding whole entities
 * into a context window wastes tokens and leaks fields nobody asked about.
 */
@Component
public class ReadTools {

    /** Hard cap regardless of what the model asks for. */
    private static final int MAX_ROWS = 25;

    private final JobService jobService;
    private final ExecutionService executionService;
    private final CronScheduleCalculator scheduleCalculator;
    private final ObjectMapper objectMapper;

    public ReadTools(JobService jobService, ExecutionService executionService,
                     CronScheduleCalculator scheduleCalculator, ObjectMapper objectMapper) {
        this.jobService = jobService;
        this.executionService = executionService;
        this.scheduleCalculator = scheduleCalculator;
        this.objectMapper = objectMapper;
    }

    public List<OpsTool> tools() {
        return List.of(listJobs(), getJob(), listExecutions(), getExecution(),
                metricsSummary(), previewSchedule());
    }

    private OpsTool listJobs() {
        return new SimpleTool(
                "list_jobs", false,
                ToolSpecification.builder()
                        .name("list_jobs")
                        .description("List scheduled jobs with their next run time and state. "
                                + "Use this first when the operator refers to a job by name.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("nameContains",
                                        "Optional case-insensitive filter on the job name")
                                .addBooleanProperty("enabledOnly",
                                        "When true, return only enabled jobs")
                                .build())
                        .build(),
                args -> {
                    Boolean enabled = Boolean.TRUE.equals(args.get("enabledOnly")) ? Boolean.TRUE : null;
                    String q = str(args.get("nameContains"));
                    var page = jobService.search(enabled, null, q,
                            PageRequest.of(0, MAX_ROWS, Sort.by("name")));
                    var rows = page.getContent().stream().map(j -> Map.of(
                            "id", j.getId().toString(),
                            "name", j.getName(),
                            "jobType", j.getJobType().name(),
                            "enabled", j.isEnabled(),
                            "cron", String.valueOf(j.getCronExpression()),
                            "timezone", j.getTimezone(),
                            "nextRunAt", String.valueOf(j.getNextRunAt()))).toList();
                    return ToolResult.data(json(Map.of("count", page.getTotalElements(), "jobs", rows)));
                });
    }

    private OpsTool getJob() {
        return new SimpleTool(
                "get_job", false,
                ToolSpecification.builder()
                        .name("get_job")
                        .description("Full detail for one job, including its next five computed runs.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("jobId", "The job's UUID")
                                .required("jobId")
                                .build())
                        .build(),
                args -> {
                    var job = jobService.get(uuid(args.get("jobId"), "jobId"));
                    return ToolResult.data(json(JobResponse.from(job, jobService.upcomingRuns(job))));
                });
    }

    private OpsTool listExecutions() {
        return new SimpleTool(
                "list_executions", false,
                ToolSpecification.builder()
                        .name("list_executions")
                        .description("Recent execution history, newest first. Use this to answer "
                                + "questions about failures, durations or what ran when.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("jobId", "Optional: restrict to one job")
                                .addEnumProperty("status", List.of("PENDING", "RUNNING", "SUCCESS",
                                        "FAILED", "CANCELLED"), "Optional status filter")
                                .addIntegerProperty("limit", "How many rows, 1-25")
                                .build())
                        .build(),
                args -> {
                    UUID jobId = args.get("jobId") == null ? null : uuid(args.get("jobId"), "jobId");
                    ExecutionStatus status = args.get("status") == null
                            ? null : ExecutionStatus.valueOf(String.valueOf(args.get("status")));
                    int limit = clamp(args.get("limit"));
                    var page = executionService.search(jobId, status, null, null,
                            PageRequest.of(0, limit, Sort.by(Sort.Direction.DESC, "scheduledFor")));
                    var rows = page.getContent().stream().map(e -> {
                        var r = ExecutionResponse.from(e);
                        return Map.of(
                                "id", String.valueOf(r.id()),
                                "jobName", String.valueOf(r.jobName()),
                                "status", String.valueOf(r.status()),
                                "scheduledFor", String.valueOf(r.scheduledFor()),
                                "durationMs", String.valueOf(r.durationMs()),
                                "failureReason", String.valueOf(r.failureReason()));
                    }).toList();
                    return ToolResult.data(json(Map.of("count", page.getTotalElements(),
                            "executions", rows)));
                });
    }

    private OpsTool getExecution() {
        return new SimpleTool(
                "get_execution", false,
                ToolSpecification.builder()
                        .name("get_execution")
                        .description("Full detail for one execution: timings, which replica ran it, "
                                + "the result, and the failure reason if it failed. Use this when "
                                + "the operator asks why something failed.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("executionId", "The execution's UUID")
                                .required("executionId")
                                .build())
                        .build(),
                args -> {
                    var execution = executionService.get(uuid(args.get("executionId"), "executionId"));
                    return ToolResult.data(json(ExecutionResponse.from(execution)));
                });
    }

    private OpsTool metricsSummary() {
        return new SimpleTool(
                "metrics_summary", false,
                ToolSpecification.builder()
                        .name("metrics_summary")
                        .description("Counts by status, average duration, failure rate and how far "
                                + "behind the scheduler is. Use this for 'how is it doing' questions.")
                        .parameters(JsonObjectSchema.builder().build())
                        .build(),
                args -> ToolResult.data(json(executionService.metricsSummary())));
    }

    private OpsTool previewSchedule() {
        return new SimpleTool(
                "preview_schedule", false,
                ToolSpecification.builder()
                        .name("preview_schedule")
                        .description("Validate a cron expression and return its next runs. Always use "
                                + "this before suggesting a schedule, rather than reasoning about "
                                + "cron semantics yourself.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("cronExpression", "Six-field cron: second minute "
                                        + "hour day-of-month month day-of-week")
                                .addStringProperty("timezone", "IANA zone id")
                                .required("cronExpression")
                                .build())
                        .build(),
                args -> {
                    String cron = str(args.get("cronExpression"));
                    String tz = jobService.resolveTimezone(str(args.get("timezone")));
                    // Same validators a hand-typed cron faces. An invalid expression
                    // throws, and the loop feeds the message back so the model can
                    // correct itself rather than inventing a plausible answer.
                    scheduleCalculator.assertNotTooFrequent(
                            scheduleCalculator.parseCron(cron), scheduleCalculator.parseZone(tz));
                    var runs = scheduleCalculator.nextFireTimes(
                            com.example.scheduler.job.domain.ScheduleType.RECURRING, cron, tz, null, 5);
                    return ToolResult.data(json(Map.of(
                            "cronExpression", cron, "timezone", tz, "valid", true, "nextRuns", runs)));
                });
    }

    static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static UUID uuid(Object value, String field) {
        try {
            return UUID.fromString(String.valueOf(value));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(field + " must be a UUID, got: " + value);
        }
    }

    private static int clamp(Object limit) {
        if (limit instanceof Number n) {
            return Math.clamp(n.intValue(), 1, MAX_ROWS);
        }
        return 10;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{\"error\":\"could not serialise tool result\"}";
        }
    }

    /** Small adapter so each tool is a lambda rather than a class. */
    record SimpleTool(String name, boolean mutating, ToolSpecification specification,
                      java.util.function.Function<Map<String, Object>, ToolResult> fn)
            implements OpsTool {
        @Override
        public ToolResult execute(Map<String, Object> arguments) {
            return fn.apply(arguments);
        }
    }
}
