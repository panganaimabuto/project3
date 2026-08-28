package com.example.scheduler.ai.tools;

import dev.langchain4j.agent.tool.ToolSpecification;
import java.util.Map;

/**
 * One capability the operations assistant may use.
 *
 * <p>Tools come in two kinds and the distinction is the whole safety argument:
 *
 * <ul>
 *   <li><b>Read tools</b> ({@link #mutating()} false) execute during the chat
 *       loop. They cannot change anything, so letting a model call them freely
 *       costs nothing worse than a wasted query.</li>
 *   <li><b>Mutating tools</b> never execute here at all. They validate their
 *       arguments and return a {@link ProposedAction} describing what
 *       <em>would</em> happen. A human confirms it in the console, and the
 *       confirmation is then sent to the ordinary REST endpoint that the
 *       equivalent button already calls.</li>
 * </ul>
 *
 * <p>That second rule is why there is no new privileged path in this feature.
 * The model cannot reach a mutation the UI could not already perform, cannot
 * bypass {@code @PreAuthorize}, and cannot act without a person clicking. The
 * brief is explicit that model output must not perform privileged actions
 * without deterministic validation and user confirmation; here it structurally
 * cannot.
 */
public interface OpsTool {

    /** Stable name the model calls. Snake case, because models predict it better. */
    String name();

    /** True if invoking this would change state. Mutating tools only ever propose. */
    boolean mutating();

    /** The schema handed to the model. */
    ToolSpecification specification();

    /**
     * Runs a read tool, or validates and describes a mutating one.
     *
     * @param arguments already parsed from the model's JSON
     * @return for a read tool, the data to feed back into the conversation; for
     *         a mutating tool, a {@link ProposedAction} awaiting confirmation
     */
    ToolResult execute(Map<String, Object> arguments);
}
