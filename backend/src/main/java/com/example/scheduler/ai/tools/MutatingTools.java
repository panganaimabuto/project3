package com.example.scheduler.ai.tools;

import com.example.scheduler.ai.tools.ReadTools.SimpleTool;
import com.example.scheduler.job.app.JobPayloadValidator;
import com.example.scheduler.job.app.JobService;
import com.example.scheduler.job.domain.Job;
import com.example.scheduler.job.domain.JobType;
import com.example.scheduler.scheduling.CronScheduleCalculator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The tools that would change something -- and therefore never do.
 *
 * <p>Each one validates its arguments against the real domain (the job must
 * exist, the cron must parse, the zone must be real) and then returns a
 * {@link ProposedAction} naming an existing REST endpoint. Nothing is written.
 *
 * <p>The console renders the proposal as a confirmation card. When the operator
 * agrees, the console calls that endpoint itself, with the operator's own token
 * and the same {@code @PreAuthorize} checks as the equivalent button. So:
 *
 * <ul>
 *   <li>the assistant cannot act without a person clicking;</li>
 *   <li>it cannot reach anything the console could not already do;</li>
 *   <li>it cannot escalate privilege, because it never holds a credential;</li>
 *   <li>and a VIEWER confirming a proposal still gets a 403 from the endpoint.</li>
 * </ul>
 *
 * <p>Validating here rather than only at confirmation time is deliberate: it
 * means a hallucinated job id becomes an error the model can see and correct
 * mid-conversation, instead of a confirmation card that fails after the operator
 * has already agreed to it.
 */
@Component
public class MutatingTools {

    private final JobService jobService;
    private final JobPayloadValidator payloadValidator;
    private final CronScheduleCalculator scheduleCalculator;
    private final ObjectMapper objectMapper;

    public MutatingTools(JobService jobService, JobPayloadValidator payloadValidator,
                         CronScheduleCalculator scheduleCalculator, ObjectMapper objectMapper) {
        this.jobService = jobService;
        this.payloadValidator = payloadValidator;
        // Depend on the validator itself rather than routing through JobService.
        // Same rules either way, but the dependency is honest: this class needs
        // to validate a cron, not to ask a service to do it on its behalf.
        this.scheduleCalculator = scheduleCalculator;
        this.objectMapper = objectMapper;
    }

    public List<OpsTool> tools() {
        return List.of(createJob(), runJobNow(), setJobEnabled(), cancelExecution());
    }

    /**
     * Proposes a new job.
     *
     * <p>The most dangerous tool here, and therefore the most thoroughly checked.
     * It runs the payload through the same {@link JobPayloadValidator} the API
     * uses and the schedule through the same cron and timezone validation, so a
     * model that invents a field, picks the wrong payload shape for a job type,
     * or produces an unrunnable cron is told at proposal time. The operator only
     * ever sees a card for something that would actually have been accepted.
     *
     * <p>The body it emits is exactly a {@code CreateJobRequest}, so confirming
     * is an ordinary POST to /api/v1/jobs -- no translation layer, and nothing
     * the create form could not have submitted.
     */
    private OpsTool createJob() {
        return new SimpleTool(
                "create_job", true,
                ToolSpecification.builder()
                        .name("create_job")
                        .description("Propose creating a new scheduled job. Does NOT create it: "
                                + "returns a suggestion for the operator to confirm. Call "
                                + "preview_schedule first to check the cron expression.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("name", "Unique, human-readable job name")
                                .addStringProperty("description", "Optional. What an operator "
                                        + "needs to know about this job at 3am.")
                                .addEnumProperty("jobType", List.of("DELAYED_TASK", "DATA_SUMMARY"),
                                        "DELAYED_TASK sleeps in observable steps; DATA_SUMMARY "
                                                + "aggregates sample_orders over a date window.")
                                .addStringProperty("payloadJson",
                                        "The payload as a JSON object string. For DELAYED_TASK: "
                                                + "{\"durationSeconds\":1-300,\"steps\":1-100,"
                                                + "\"failAtStep\":optional}. For DATA_SUMMARY: "
                                                + "{\"from\":\"YYYY-MM-DD\",\"to\":\"YYYY-MM-DD\","
                                                + "\"groupBy\":\"day|status|region\"}.")
                                .addStringProperty("cronExpression",
                                        "Six-field cron: second minute hour day-of-month month "
                                                + "day-of-week. No L, W or # support.")
                                .addStringProperty("timezone",
                                        "IANA zone id the cron is read in. Defaults to the "
                                                + "console default when omitted.")
                                .addBooleanProperty("enabled",
                                        "Whether it starts enabled. Defaults to true.")
                                .required("name", "jobType", "payloadJson", "cronExpression")
                                .build())
                        .build(),
                args -> {
                    String name = requireText(args.get("name"), "name");
                    JobType jobType = parseJobType(args.get("jobType"));
                    String cron = requireText(args.get("cronExpression"), "cronExpression");
                    String timezone = jobService.resolveTimezone(ReadTools.str(args.get("timezone")));
                    boolean enabled = !Boolean.FALSE.equals(args.get("enabled"));

                    // A duplicate name would 409 after the operator agreed. Better
                    // to find out now, while the model can still pick another.
                    var existing = jobService.search(null, null, name,
                            org.springframework.data.domain.PageRequest.of(0, 5));
                    if (existing.getContent().stream()
                            .anyMatch(j -> j.getName().equalsIgnoreCase(name))) {
                        throw new IllegalArgumentException(
                                "A job named '" + name + "' already exists. Choose another name.");
                    }

                    Map<String, Object> payload = parsePayload(args.get("payloadJson"));
                    // Same validators the API applies. An invalid payload or an
                    // unrunnable schedule is rejected here, not after confirmation.
                    payloadValidator.validate(jobType, payload);
                    var parsedCron = scheduleCalculator.parseCron(cron);
                    var zone = scheduleCalculator.parseZone(timezone);
                    scheduleCalculator.assertNotTooFrequent(parsedCron, zone);

                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("name", name);
                    String description = ReadTools.str(args.get("description"));
                    if (description != null && !description.isBlank()) {
                        body.put("description", description);
                    }
                    body.put("jobType", jobType.name());
                    body.put("payload", payload);
                    body.put("scheduleType", "RECURRING");
                    body.put("cronExpression", cron.trim());
                    body.put("timezone", timezone);
                    body.put("enabled", enabled);

                    var action = new ProposedAction(
                            "create_job", "POST", "/api/v1/jobs", body,
                            "Create '" + name + "'",
                            (enabled
                                    ? "The job is created and starts running on its schedule."
                                    : "The job is created but disabled, so it will not fire yet.")
                                    + " Cron " + cron.trim() + " in " + timezone + ".");
                    return ToolResult.proposal(action,
                            "Prepared a confirmation to create '" + name
                                    + "'. It has not been created.");
                });
    }

    private static String requireText(Object value, String field) {
        String text = ReadTools.str(value);
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(field + " is required.");
        }
        return text.trim();
    }

    private static JobType parseJobType(Object value) {
        try {
            return JobType.valueOf(String.valueOf(value).trim().toUpperCase(java.util.Locale.ROOT));
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(
                    "jobType must be DELAYED_TASK or DATA_SUMMARY, got: " + value);
        }
    }

    private Map<String, Object> parsePayload(Object value) {
        String raw = ReadTools.str(value);
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("payloadJson is required.");
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<Map<String, Object>>() { });
        } catch (Exception ex) {
            throw new IllegalArgumentException("payloadJson was not a valid JSON object: " + raw);
        }
    }

    private OpsTool runJobNow() {
        return new SimpleTool(
                "run_job_now", true,
                ToolSpecification.builder()
                        .name("run_job_now")
                        .description("Propose running a job immediately. This does NOT run it: it "
                                + "returns a suggestion the operator must confirm.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("jobId", "The job's UUID, from list_jobs")
                                .required("jobId")
                                .build())
                        .build(),
                args -> {
                    Job job = jobService.get(ReadTools.uuid(args.get("jobId"), "jobId"));
                    if (!job.isEnabled()) {
                        // Better to say so now than to hand over a card that 4xxs.
                        throw new IllegalArgumentException(
                                "Job '" + job.getName() + "' is disabled. Propose enabling it first.");
                    }
                    var action = new ProposedAction(
                            "run_job_now", "POST",
                            "/api/v1/jobs/" + job.getId() + "/run", null,
                            "Run '" + job.getName() + "' now",
                            "Starts one extra execution immediately, in addition to its schedule.");
                    return ToolResult.proposal(action,
                            "Prepared a confirmation to run '" + job.getName()
                                    + "'. Waiting for the operator to confirm; it has not run.");
                });
    }

    private OpsTool setJobEnabled() {
        return new SimpleTool(
                "set_job_enabled", true,
                ToolSpecification.builder()
                        .name("set_job_enabled")
                        .description("Propose enabling or disabling a job. Returns a suggestion for "
                                + "the operator to confirm; it does not change anything.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("jobId", "The job's UUID")
                                .addBooleanProperty("enabled", "true to enable, false to disable")
                                .required("jobId", "enabled")
                                .build())
                        .build(),
                args -> {
                    Job job = jobService.get(ReadTools.uuid(args.get("jobId"), "jobId"));
                    boolean enabled = Boolean.TRUE.equals(args.get("enabled"));
                    if (job.isEnabled() == enabled) {
                        throw new IllegalArgumentException("Job '" + job.getName() + "' is already "
                                + (enabled ? "enabled" : "disabled") + "; nothing to change.");
                    }
                    var action = new ProposedAction(
                            "set_job_enabled", "PATCH",
                            "/api/v1/jobs/" + job.getId() + "/enabled",
                            Map.of("enabled", enabled),
                            (enabled ? "Enable '" : "Disable '") + job.getName() + "'",
                            enabled
                                    ? "The job resumes on its schedule from the next fire time."
                                    : "The job stops firing. Runs already in flight are unaffected.");
                    return ToolResult.proposal(action,
                            "Prepared a confirmation to " + (enabled ? "enable" : "disable")
                                    + " '" + job.getName() + "'. Nothing has changed yet.");
                });
    }

    private OpsTool cancelExecution() {
        return new SimpleTool(
                "cancel_execution", true,
                ToolSpecification.builder()
                        .name("cancel_execution")
                        .description("Propose cancelling a pending or running execution. Returns a "
                                + "suggestion for the operator to confirm.")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("executionId",
                                        "The execution's UUID, from list_executions")
                                .required("executionId")
                                .build())
                        .build(),
                args -> {
                    UUID id = ReadTools.uuid(args.get("executionId"), "executionId");
                    var action = new ProposedAction(
                            "cancel_execution", "POST",
                            "/api/v1/executions/" + id + "/cancel", null,
                            "Cancel execution " + id.toString().substring(0, 8),
                            "A pending run is cancelled outright. A running one is asked to stop and "
                                    + "halts at its next checkpoint, so it may still finish.");
                    return ToolResult.proposal(action,
                            "Prepared a confirmation to cancel execution " + id
                                    + ". It has not been cancelled.");
                });
    }
}
