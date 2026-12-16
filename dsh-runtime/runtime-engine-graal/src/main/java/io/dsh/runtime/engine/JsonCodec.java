package io.dsh.runtime.engine;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class JsonCodec {
    public static final ObjectMapper MAPPER = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64).maxStringLength(262144).build())
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private JsonCodec() { }
    public static JsonNode parse(String json) {
        try { return MAPPER.readTree(json); }
        catch (Exception e) { throw new ExecutionFailure(ExecutionFailure.Code.INVALID_INPUT, "Invalid JSON", e); }
    }
    public static String stringify(Object value) {
        try { return MAPPER.writeValueAsString(value); }
        catch (Exception e) { throw new ExecutionFailure(ExecutionFailure.Code.INVALID_RESULT, "Value is not JSON", e); }
    }
}
