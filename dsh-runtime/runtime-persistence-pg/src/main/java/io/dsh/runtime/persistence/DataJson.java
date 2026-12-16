package io.dsh.runtime.persistence;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import java.nio.charset.StandardCharsets;

public final class DataJson {
    public static final ObjectMapper MAPPER = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(65536).build())
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            // Absent optional record properties stay absent (stable definition hashes); map entries keep nulls.
            .setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    private DataJson() {}
    public static String write(Object value) {
        try { return MAPPER.writeValueAsString(value); }
        catch (Exception e) { throw new PlatformException(ErrorCode.VALIDATION_ERROR, "Invalid JSON"); }
    }
    public static <T> T read(String text, Class<T> type) {
        try { return MAPPER.readValue(text, type); }
        catch (Exception e) { throw new PlatformException(ErrorCode.VALIDATION_ERROR, "Invalid JSON"); }
    }
    public static void bound(Object value) { bounded(value); }

    /** The JSON of {@code value}, which may not exceed 64 KiB. */
    public static String bounded(Object value) {
        String json = write(value);
        if (bytes(json) > MAX_BYTES) throw tooLarge();
        return json;
    }

    /**
     * {@link #bound} for a list that is read element by element: {@link #add} fails with the element that takes the list
     * past 64 KiB, as bounding the whole list after every element would, but serializes each element once.
     */
    public static final class ListBound {
        private int elements, bytes = 2;   // the enclosing brackets
        public void add(Object element) {
            bytes += bytes(write(element)) + (elements++ == 0 ? 0 : 1);   // and the comma before it
            if (bytes > MAX_BYTES) throw tooLarge();
        }
    }

    private static final int MAX_BYTES = 65536;
    private static int bytes(String json) { return json.getBytes(StandardCharsets.UTF_8).length; }
    private static PlatformException tooLarge() {
        return new PlatformException(ErrorCode.RESOURCE_LIMIT, "数据结果超过 64 KiB", java.util.Map.of("rule", "result_size",
                "hint", "用 fields 只取需要的字段，或缩小 limit"));
    }
}
