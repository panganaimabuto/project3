package com.example.scheduler.ai.tools;

/**
 * What a tool hands back.
 *
 * <p>{@code data} goes into the conversation as the tool result the model reads.
 * {@code proposedAction} is present only for a mutating tool, and is surfaced to
 * the operator as something to confirm rather than being acted on.
 */
public record ToolResult(String data, ProposedAction proposedAction) {

    public static ToolResult data(String json) {
        return new ToolResult(json, null);
    }

    public static ToolResult proposal(ProposedAction action, String modelFacingSummary) {
        return new ToolResult(modelFacingSummary, action);
    }

    public boolean requiresConfirmation() {
        return proposedAction != null;
    }
}
