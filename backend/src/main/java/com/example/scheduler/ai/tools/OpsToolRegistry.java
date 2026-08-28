package com.example.scheduler.ai.tools;

import dev.langchain4j.agent.tool.ToolSpecification;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Every tool the assistant may use, indexed by the name the model calls. */
@Component
public class OpsToolRegistry {

    private final Map<String, OpsTool> byName = new LinkedHashMap<>();

    public OpsToolRegistry(ReadTools readTools, MutatingTools mutatingTools) {
        for (OpsTool tool : readTools.tools()) {
            byName.put(tool.name(), tool);
        }
        for (OpsTool tool : mutatingTools.tools()) {
            byName.put(tool.name(), tool);
        }
    }

    public List<ToolSpecification> specifications() {
        return byName.values().stream().map(OpsTool::specification).toList();
    }

    /** Null for a name the model invented, which the loop reports back to it. */
    public OpsTool find(String name) {
        return byName.get(name);
    }

    public List<String> names() {
        return List.copyOf(byName.keySet());
    }
}
