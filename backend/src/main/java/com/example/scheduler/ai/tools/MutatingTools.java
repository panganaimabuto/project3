package com.example.scheduler.ai.tools;

import com.example.scheduler.ai.tools.ReadTools.SimpleTool;
import com.example.scheduler.job.app.JobService;
import com.example.scheduler.job.domain.Job;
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

    public MutatingTools(JobService jobService) {
        this.jobService = jobService;
    }

    public List<OpsTool> tools() {
        return List.of(runJobNow(), setJobEnabled(), cancelExecution());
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
