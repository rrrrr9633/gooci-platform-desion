package io.dsh.runtime.control;

import io.dsh.runtime.contract.AppModel.*;
import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Authoritative {@code app.json} and revision rules. The DSH plugin only checks JSON syntax; every semantic rule
 * lives here so that it cannot drift between the authoring tool and the runtime.
 */
public final class ManifestRules {
    public static final int MAX_SOURCE_BYTES = 256 * 1024;
    public static final int MAX_TOTAL_SOURCE_BYTES = 4 * 1024 * 1024;
    public static final int MAX_FUNCTIONS = 128;
    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9-]{1,31}");
    private static final Pattern FUNCTION = Pattern.compile("[a-z][A-Za-z0-9_]{0,63}");
    private static final Pattern ENTITY = Pattern.compile("[a-z][a-z0-9_]{0,47}");
    private static final Pattern PAGE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,127}\\.html");
    private ManifestRules() {}

    public static boolean functionName(String value) { return value != null && FUNCTION.matcher(value).matches(); }

    /** Validates and normalizes a manifest; maps are key-sorted and absent collections become empty. */
    public static Manifest manifest(Manifest m) {
        if (m == null) throw invalid("缺少 app.json 清单", "manifest");
        if (m.code() == null || !CODE.matcher(m.code()).matches())
            throw invalid("code 必须是小写字母开头的 2–32 位小写字母、数字或连字符", "manifest.code");
        String name = label(m.name(), 80, "manifest.name");
        var pages = new ArrayList<Page>();
        var paths = new HashSet<String>();
        var declaredPages = m.pages() == null ? List.<Page>of() : m.pages();
        if (declaredPages.size() > 64) throw invalid("pages 最多 64 个", "manifest.pages");
        for (var page : declaredPages) {
            if (page == null || page.path() == null || !PAGE.matcher(page.path()).matches() || page.path().contains("..") || page.path().contains("//"))
                throw invalid("页面 path 必须是相对路径的 .html 文件，不能包含 ..", "manifest.pages");
            if (!paths.add(page.path())) throw invalid("页面 path 重复：" + page.path(), "manifest.pages");
            pages.add(new Page(page.path(), label(page.title(), 80, "manifest.pages.title")));
        }
        var functions = new TreeMap<String, FunctionPolicy>();
        if (m.functions() != null) {
            if (m.functions().size() > MAX_FUNCTIONS) throw invalid("functions 最多 " + MAX_FUNCTIONS + " 个", "manifest.functions");
            for (var entry : m.functions().entrySet()) {
                if (!functionName(entry.getKey()))
                    throw invalid("函数名必须是小写字母开头的 1–64 位字母、数字或下划线", "manifest.functions");
                String description = entry.getValue() == null || entry.getValue().description() == null ? null
                        : label(entry.getValue().description(), 200, "manifest.functions." + entry.getKey() + ".description");
                functions.put(entry.getKey(), new FunctionPolicy(description));
            }
        }
        var entities = new TreeMap<String, EntityPolicy>();
        if (m.entities() != null) {
            if (m.entities().size() > 128) throw invalid("entities 最多 128 个", "manifest.entities");
            for (var entry : m.entities().entrySet()) {
                if (entry.getKey() == null || !ENTITY.matcher(entry.getKey()).matches() || entry.getKey().startsWith("pg_"))
                    throw invalid("实体名必须是小写字母开头的 1–48 位小写字母、数字或下划线", "manifest.entities");
                entities.put(entry.getKey(), new EntityPolicy(entry.getValue() != null && Boolean.TRUE.equals(entry.getValue().pageRead())));
            }
        }
        return new Manifest(m.code(), name, List.copyOf(pages), Collections.unmodifiableMap(functions), Collections.unmodifiableMap(entities));
    }

    /** Validates function sources against the manifest; every declared function needs exactly one source. */
    public static SortedMap<String, String> sources(Manifest manifest, Map<String, String> sources) {
        if (sources == null) throw invalid("缺少 functions 源码", "functions");
        if (!sources.keySet().equals(manifest.functions().keySet())) {
            var missing = new TreeSet<>(manifest.functions().keySet()); missing.removeAll(sources.keySet());
            var undeclared = new TreeSet<>(sources.keySet()); undeclared.removeAll(manifest.functions().keySet());
            undeclared.removeIf(n -> !functionName(n));
            throw invalid("app.json 的 functions 与提交的源码不一致" + (missing.isEmpty() ? "" : "；缺少源码：" + String.join(", ", missing))
                    + (undeclared.isEmpty() ? "" : "；未在清单中声明：" + String.join(", ", undeclared)), "functions");
        }
        long total = 0;
        var result = new TreeMap<String, String>();
        for (var entry : sources.entrySet()) {
            String source = entry.getValue();
            int bytes = source == null ? 0 : source.getBytes(StandardCharsets.UTF_8).length;
            if (bytes < 1 || bytes > MAX_SOURCE_BYTES) throw invalid("函数 " + entry.getKey() + " 的源码需为 1 字节到 256 KiB", "functions." + entry.getKey());
            total += bytes;
            result.put(entry.getKey(), source);
        }
        if (total > MAX_TOTAL_SOURCE_BYTES) throw invalid("函数源码总计不能超过 4 MiB", "functions");
        return result;
    }

    private static String label(String value, int max, String path) {
        if (value == null || value.isBlank() || value.length() > max) throw invalid(path + " 需要 1–" + max + " 个字符", path);
        return value.strip();
    }

    static PlatformException invalid(String message, String path) {
        return new PlatformException(ErrorCode.VALIDATION_ERROR, message, Map.of("path", path, "rule", "manifest"));
    }
}
