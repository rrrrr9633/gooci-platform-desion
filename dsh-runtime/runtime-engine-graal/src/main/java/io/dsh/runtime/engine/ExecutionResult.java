package io.dsh.runtime.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public record ExecutionResult(JsonNode result, List<JsonNode> logs) {
    public ExecutionResult { logs = List.copyOf(logs); }
}
