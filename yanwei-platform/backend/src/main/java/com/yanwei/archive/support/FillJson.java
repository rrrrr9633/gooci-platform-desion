package com.yanwei.archive.support;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yanwei.archive.web.dto.FillAnchorView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @ClassName FillJson
 * @Description 填参锚点 / 列 / 规格值
 */
public final class FillJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<List<FillAnchorView>> ANCHORS = new TypeReference<>() {};
    private static final TypeReference<List<String>> COLS = new TypeReference<>() {};
    private static final TypeReference<Map<String, String>> VALUES = new TypeReference<>() {};

    private FillJson() {}

    public static List<FillAnchorView> anchors(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return MAPPER.readValue(json, ANCHORS);
        } catch (Exception e) {
            return List.of();
        }
    }

    public static List<String> cols(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return MAPPER.readValue(json, COLS);
        } catch (Exception e) {
            return List.of();
        }
    }

    public static Map<String, String> values(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return MAPPER.readValue(json, VALUES);
        } catch (Exception e) {
            return Map.of();
        }
    }

    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value == null ? List.of() : value);
        } catch (Exception e) {
            return "[]";
        }
    }

    public static String writeMap(Map<String, String> values) {
        try {
            Map<String, String> copy = values == null ? Map.of() : new LinkedHashMap<>(values);
            return MAPPER.writeValueAsString(copy);
        } catch (Exception e) {
            return "{}";
        }
    }
}
