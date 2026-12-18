package com.yanwei.platform.mod;

import java.util.Map;

/**
 * invoke 入参。只认扁平键，不解析各包自己的请求体结构。
 */
public final class ModArgs {

    private final Map<String, Object> map;

    private ModArgs(Map<String, Object> map) {
        this.map = map;
    }

    public static ModArgs of(Map<String, Object> map) {
        return new ModArgs(map == null ? Map.of() : map);
    }

    public String str(String key) {
        Object value = map.get(key);
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equals(text) ? null : text;
    }

    public Long lng(String key) {
        Object value = map.get(key);
        if (value == null) return null;
        if (value instanceof Number number) return number.longValue();
        String text = str(key);
        if (text == null) return null;
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key + " 不是数字");
        }
    }

    public long requireId() {
        Long id = lng("id");
        if (id == null) throw new IllegalArgumentException("缺少 id");
        return id;
    }
}
