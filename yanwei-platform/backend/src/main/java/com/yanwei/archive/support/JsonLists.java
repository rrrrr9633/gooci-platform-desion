package com.yanwei.archive.support;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * @ClassName JsonLists
 * @Description 图档附加字段（产品/版本/日志）存 TEXT JSON
 */
public final class JsonLists {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() {};

    private JsonLists() {}

    public static List<Map<String, Object>> read(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return MAPPER.readValue(json, LIST);
        } catch (Exception e) {
            return List.of();
        }
    }
}
