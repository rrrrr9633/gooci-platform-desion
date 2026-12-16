package io.dsh.runtime.persistence;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import java.util.*;

/** Authoritative entity definition rules shared by migrations, CRUD and the transaction SDK. */
public final class DataRules {
    /** Platform-maintained columns of every entity table. The platform has no user identity, so there is no created_by. */
    public static final List<String> SYSTEM_COLUMNS = List.of("id", "version", "created_at", "updated_at");
    public static final Set<String> SYSTEM_FIELDS = Set.copyOf(SYSTEM_COLUMNS);
    /** Generated unprivileged LOGIN role of one application schema (see {@link #runtimeRole}). */
    public static final String RUNTIME_ROLE = "(dsh_rt_test_[a-f0-9]{8}_)?[a-z][a-z0-9]{1,15}_[a-z][a-z0-9_]{1,31}_(dev|prod)_app";
    /** The shared runtime login role of one runtime (control schema) on a target database; see {@link #executorRole}. */
    public static final String EXECUTOR_ROLE = "[a-z][a-z0-9_]{0,57}_exec";
    public static final int MAX_FIELDS = 100;
    public static final int MAX_INDEXES = 8;
    private static final String LOGICAL = "[a-z][a-z0-9_]{0,47}";
    private static final String OPTION = "[A-Za-z0-9_-]{1,64}";
    private DataRules() {}

    public static String name(String value) {
        if (value == null || !value.matches(LOGICAL) || reserved(value))
            throw invalid("名称必须是小写字母开头的 1–48 位字母、数字或下划线，且不以 pg_、dsh_ 开头", detail("rule", "identifier"));
        return value;
    }
    /** {@code pg_} is PostgreSQL's; {@code dsh_} is kept for platform objects such as temporary names during renames. */
    public static boolean reserved(String value) { return value.startsWith("pg_") || value.startsWith("dsh_"); }

    /**
     * Readable application schema {@code <prefix><tenant code>_<app code>_<environment>}; the app code's hyphens become
     * underscores. Tenant codes contain no underscore and the environment is the last segment, so names are unambiguous.
     * {@code prefix} is empty in deployments and {@code dsh_rt_test_<8 hex>_} in database tests.
     */
    public static String appSchema(String prefix, String tenantCode, String appCode, Environment environment) {
        String schema = prefix + tenantCode + "_" + appCode.replace('-', '_') + "_" + environment.name();
        if (!schema.matches("[a-z][a-z0-9_]{0,56}"))
            throw new PlatformException(ErrorCode.VALIDATION_ERROR, "应用 schema 名 " + (schema.length() > 80 ? schema.substring(0, 80) : schema)
                    + " 无效或超过 57 个字符", detail("rule", "schema_name", "hint", "缩短租户编码或应用编码"));
        return schema;
    }
    public static String ownerRole(String schema) { return physical(schema + "_owner"); }
    public static String runtimeRole(String schema) { return physical(schema + "_app"); }
    /**
     * Name of the shared runtime login role: {@code <control schema>_exec}, or {@code <test prefix>exec} for database
     * tests. Roles are cluster-wide, so runtimes with different control schemas on one server never share it.
     */
    public static String executorRole(String controlSchema, String objectPrefix) {
        String name = objectPrefix == null || objectPrefix.isEmpty() ? controlSchema + "_exec" : objectPrefix + "exec";
        if (!name.matches(EXECUTOR_ROLE)) throw new IllegalArgumentException("Invalid shared runtime login role name");
        return name;
    }
    /** True when the value is a valid logical identifier and can be echoed in a diagnostic. */
    public static boolean echoable(String value) { return value != null && value.matches(LOGICAL); }
    public static String physical(String value) {
        if (value == null || !value.matches("[a-z][a-z0-9_]{0,62}")) throw invalid("Invalid physical identifier");
        return value;
    }
    public static String quote(String value) { return "\"" + physical(value) + "\""; }

    /** Validate and normalize one entity definition. Migration instructions ({@code renamedFrom}) are kept. */
    public static Definition definition(Definition definition) {
        if (definition == null) throw invalid("缺少实体定义", detail("rule", "definition"));
        String entity = definition.name();
        if (!echoable(entity) || reserved(entity))
            throw invalid("实体名必须是小写字母开头的 1–48 位小写字母、数字或下划线，且不以 pg_、dsh_ 开头", detail("rule", "identifier"));
        if (definition.fields() == null || definition.fields().isEmpty() || definition.fields().size() > MAX_FIELDS)
            throw invalid("实体 " + entity + " 需要 1–" + MAX_FIELDS + " 个字段", detail("entity", entity, "rule", "fields"));
        if (definition.renamedFrom() != null && !echoable(definition.renamedFrom()))
            throw invalid("实体 " + entity + " 的 renamedFrom 无效", detail("entity", entity, "rule", "renamed_from"));
        var seen = new HashSet<String>();
        var fields = new ArrayList<Field>();
        for (var field : definition.fields()) fields.add(field(entity, field, seen));
        var names = fields.stream().map(Field::name).toList();
        var indexes = new ArrayList<Index>();
        var signatures = new HashSet<String>();
        if (definition.indexes() != null) {
            if (definition.indexes().size() > MAX_INDEXES) throw invalid("实体 " + entity + " 最多 " + MAX_INDEXES + " 个索引", detail("entity", entity, "rule", "indexes"));
            for (var index : definition.indexes()) {
                if (index == null || index.fields() == null || index.fields().isEmpty() || index.fields().size() > 3
                        || new HashSet<>(index.fields()).size() != index.fields().size())
                    throw invalid("实体 " + entity + " 的索引需要 1–3 个不重复字段", detail("entity", entity, "rule", "indexes"));
                for (String f : index.fields()) {
                    boolean system = Set.of("created_at", "updated_at").contains(f);
                    if (!system && !names.contains(f))
                        throw invalid("实体 " + entity + " 的索引引用了不存在的字段" + (echoable(f) ? " " + f : ""), detail("entity", entity, "field", echoable(f) ? f : null, "rule", "indexes"));
                    if (!system && fields.get(names.indexOf(f)).type() == Kind.JSON)
                        throw invalid("JSON 字段不能建索引", detail("entity", entity, "field", f, "rule", "indexes"));
                }
                boolean unique = Boolean.TRUE.equals(index.unique());
                if (!signatures.add(String.join(",", index.fields()) + (unique ? "!" : "")))
                    throw invalid("实体 " + entity + " 有重复的索引", detail("entity", entity, "rule", "indexes"));
                indexes.add(new Index(List.copyOf(index.fields()), unique));
            }
        }
        return new Definition(entity, List.copyOf(fields), label(definition.label(), entity, null), indexes.isEmpty() ? null : List.copyOf(indexes),
                definition.renamedFrom());
    }

    /** Definition as stored in the catalog: migration instructions removed. */
    public static Definition stored(Definition definition) {
        var d = definition(definition);
        var fields = d.fields().stream().map(f -> new Field(f.name(), f.type(), f.required(), f.readable(), f.writable(), f.unique(),
                f.label(), f.options(), f.target(), null)).toList();
        return new Definition(d.name(), fields, d.label(), d.indexes(), null);
    }

    /** Validate one field; {@code seen} collects names for duplicate detection. */
    public static Field field(String entity, Field field, Set<String> seen) {
        if (field == null || field.type() == null) throw invalid("实体 " + entity + " 的字段需要 name 和 type", detail("entity", entity, "rule", "field"));
        String name = field.name();
        if (!echoable(name) || name.startsWith("pg_")) throw invalid("实体 " + entity + " 有无效的字段名", detail("entity", entity, "rule", "identifier"));
        if (SYSTEM_FIELDS.contains(name)) throw invalid("字段名 " + name + " 为系统保留", detail("entity", entity, "field", name, "rule", "system_field"));
        if (!seen.add(name)) throw invalid("实体 " + entity + " 的字段 " + name + " 重复", detail("entity", entity, "field", name, "rule", "duplicate"));
        boolean readable = !Boolean.FALSE.equals(field.readable());
        boolean writable = !Boolean.FALSE.equals(field.writable());
        boolean required = Boolean.TRUE.equals(field.required()), unique = Boolean.TRUE.equals(field.unique());
        if (required && !writable) throw invalid("必填字段 " + name + " 必须可写", detail("entity", entity, "field", name, "rule", "required"));
        if (unique && field.type() == Kind.JSON) throw invalid("JSON 字段不能唯一", detail("entity", entity, "field", name, "rule", "unique"));
        List<Option> options = null;
        if (field.type() == Kind.ENUM) {
            if (field.options() == null || field.options().isEmpty() || field.options().size() > 100)
                throw invalid("ENUM 字段 " + name + " 需要 1–100 个选项", detail("entity", entity, "field", name, "rule", "options"));
            var values = new HashSet<String>();
            var normalized = new ArrayList<Option>();
            for (var option : field.options()) {
                if (option == null || option.value() == null || !option.value().matches(OPTION) || !values.add(option.value()))
                    throw invalid("ENUM 字段 " + name + " 的选项值需为 1–64 位字母、数字、_ 或 -，且不重复", detail("entity", entity, "field", name, "rule", "options"));
                normalized.add(new Option(option.value(), option.label() == null || option.label().isBlank() ? option.value() : bounded(option.label(), 40, entity, name)));
            }
            options = List.copyOf(normalized);
        } else if (field.options() != null) throw invalid("只有 ENUM 字段可以声明 options", detail("entity", entity, "field", name, "rule", "options"));
        String target = null;
        if (field.type() == Kind.REF) {
            target = field.target();
            if (target == null || !echoable(target))
                throw invalid("REF 字段 " + name + " 需要 target（同一应用中的实体名）", detail("entity", entity, "field", name, "rule", "target"));
        } else if (field.target() != null) throw invalid("只有 REF 字段可以声明 target", detail("entity", entity, "field", name, "rule", "target"));
        if (field.renamedFrom() != null && !echoable(field.renamedFrom()))
            throw invalid("字段 " + name + " 的 renamedFrom 无效", detail("entity", entity, "field", name, "rule", "renamed_from"));
        return new Field(name, field.type(), required, readable, writable, unique, label(field.label(), entity, name), options, target, field.renamedFrom());
    }

    private static String label(String value, String entity, String field) {
        if (value == null || value.isBlank()) return null;
        return bounded(value, 80, entity, field);
    }
    private static String bounded(String value, int max, String entity, String field) {
        if (value.length() > max) throw invalid("显示名最多 " + max + " 个字符", detail("entity", entity, "field", field, "rule", "label"));
        return value.strip();
    }

    /**
     * Name of a single-column constraint or index ({@code u} unique, {@code f} foreign key, {@code e} enum check,
     * {@code x} REF index). Derived from the entity's stable resource id and the column, so a failed statement maps back
     * to its field without reading server text, and renaming the entity's table keeps every name valid.
     */
    public static String constraintName(String kind, UUID entity, String column) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest((entity + "/" + column).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return kind + "_" + HexFormat.of().formatHex(digest).substring(0, 28);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public static PlatformException invalid(String message) { return new PlatformException(ErrorCode.VALIDATION_ERROR, message); }
    public static PlatformException invalid(String message, Map<String, String> details) {
        return new PlatformException(ErrorCode.VALIDATION_ERROR, message, details);
    }
    /** Ordered key/value pairs; null values are dropped. */
    public static Map<String, String> detail(String... pairs) {
        var result = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < pairs.length; i += 2) if (pairs[i + 1] != null) result.put(pairs[i], pairs[i + 1]);
        return result;
    }
    /** Physical column type; ENUM and REF constraints are added separately. */
    public static String columnType(Kind kind) {
        return switch (kind) {
            case TEXT -> "varchar(4096)"; case INTEGER -> "bigint"; case DECIMAL -> "numeric(28,8)"; case BOOLEAN -> "boolean";
            case UUID, REF -> "uuid"; case TIMESTAMP -> "timestamptz"; case JSON -> "jsonb"; case DATE -> "date"; case ENUM -> "varchar(64)";
        };
    }
    /** Human-readable expected value shape, used in diagnostics. */
    public static String expected(Kind kind) {
        return switch (kind) {
            case TEXT -> "字符串（最多 4096 字符）";
            case INTEGER -> "JS 安全整数";
            case DECIMAL -> "十进制字符串，如 \"12.34\"（最多 20 位整数、8 位小数）";
            case BOOLEAN -> "布尔值";
            case UUID -> "UUID 字符串";
            case TIMESTAMP -> "带时区的 ISO 时间字符串，如 \"2026-10-29T08:00:00Z\"";
            case JSON -> "JSON 值（序列化后最多 8192 字符）";
            case DATE -> "日期字符串，如 \"2026-10-29\"";
            case ENUM -> "选项值之一";
            case REF -> "被引用行的 id（UUID 字符串）";
        };
    }
}
