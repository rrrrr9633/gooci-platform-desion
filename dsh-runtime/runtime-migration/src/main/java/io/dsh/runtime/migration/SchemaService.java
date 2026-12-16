package io.dsh.runtime.migration;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.contract.SchemaModel.*;
import io.dsh.runtime.control.ControlService;
import io.dsh.runtime.migration.SchemaPlanner.*;
import io.dsh.runtime.persistence.DataJson;
import io.dsh.runtime.persistence.DataRules;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static io.dsh.runtime.persistence.DataRules.detail;

/**
 * Table structure migrations for an application environment: plan with data checks, approval-gated apply in one
 * target transaction, schema export and generated TypeScript declarations. Prod migrations run with publishing.
 */
public final class SchemaService {
    private static final Duration PLAN_TTL = Duration.ofMinutes(30);
    private final DataResourceService data;
    private final ControlService control;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SchemaService(DataSource controlDb, DataResourceService data, ControlService control) {
        this.data = data; this.control = control;
        this.jdbc = new JdbcTemplate(controlDb);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(controlDb));
        this.tx.setTimeout(90);
    }

    /** Strict parse: unknown or mistyped fields are reported with their JSON path. */
    public static PlanRequest parse(String body) { return strict(body, PlanRequest.class); }

    /** Parse a request body, rejecting unknown and mistyped fields with their path. */
    public static <T> T strict(String body, Class<T> type) {
        if (body == null || body.isBlank()) throw invalid("请求体为空", "body");
        try { return DataJson.MAPPER.readValue(body, type); }
        catch (com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException e) { throw pathError("不支持的字段 ", e); }
        catch (com.fasterxml.jackson.databind.exc.MismatchedInputException e) { throw pathError("类型不正确：", e); }
        catch (Exception e) { throw invalid("请求体不是有效的 JSON", "body"); }
    }
    private static PlatformException pathError(String prefix, com.fasterxml.jackson.databind.JsonMappingException e) {
        String path = e.getPath().stream().map(r -> r.getFieldName() != null ? r.getFieldName() : "[" + r.getIndex() + "]")
                .map(s -> s.matches("[A-Za-z0-9_.\\[\\]-]{1,64}") ? s : "?").collect(Collectors.joining(".")).replace(".[", "[");
        return new PlatformException(ErrorCode.VALIDATION_ERROR, prefix + path, detail("path", path.isEmpty() ? "body" : path, "rule", "schema"));
    }

    public Plan plan(RequestActor actor, UUID tenant, UUID app, Environment environment, PlanRequest request) {
        control.authorizeAppData(actor, tenant, app, "schema:manage");
        devOnly(environment);
        return planFor(actor, tenant, app, data.bindingFor(tenant, app, environment), request, UUID.randomUUID());
    }

    /** Prod migration of a publish plan and the dev schema version its target definitions were taken from. */
    public record ProdPlan(Plan plan, int devVersion) {}

    /**
     * Plan prod towards the current dev definitions. Renames applied in dev since {@code baseDevVersion} (the dev
     * version prod was last aligned to) become {@code renamedFrom} again, and only items already deprecated in prod
     * and gone from dev are purged. Data checks run against prod data. The caller authorizes publishing; the plan is
     * applied only through {@link #applyPublished}.
     */
    public ProdPlan planProd(RequestActor actor, UUID tenant, UUID app, UUID planId, int baseDevVersion) {
        control.authorizeAppData(actor, tenant, app, "schema:manage");
        var dev = data.bindingFor(tenant, app, Environment.dev);
        var prod = data.bindingFor(tenant, app, Environment.prod);
        var history = jdbc.query("SELECT p.request::text, p.steps::text FROM " + table("schema_versions") + " v JOIN " + table("schema_plans")
                + " p ON p.id = v.plan_id WHERE v.binding_id = ? AND v.version > ? AND v.version <= ? ORDER BY v.version",
                (r, n) -> new ProdSchemaRequest.History(DataJson.read(r.getString(1), PlanRequest.class), List.of(DataJson.read(r.getString(2), Step[].class))),
                dev.id(), baseDevVersion, dev.schemaVersion());
        var request = ProdSchemaRequest.compose(current(prod), history, current(dev));
        return new ProdPlan(planFor(actor, tenant, app, prod, request, planId), dev.schemaVersion());
    }

    private Plan planFor(RequestActor actor, UUID tenant, UUID app, DataResourceService.Binding b, PlanRequest request, UUID planId) {
        var current = current(b);
        var result = SchemaPlanner.plan(current, request, planId);
        var steps = checked(tenant, b, current, result);
        boolean approval = steps.stream().anyMatch(s -> s.category() == Category.APPROVAL);
        boolean blocked = steps.stream().anyMatch(s -> s.violations() != null && s.violations() > 0);
        Instant created = Instant.now(), expires = created.plus(PLAN_TTL);
        jdbc.update("INSERT INTO " + table("schema_plans") + " (id, tenant_id, app_id, binding_id, base_version, request, steps,"
                        + " requires_approval, blocked, status, created_by, created_at, expires_at) VALUES (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, 'PENDING', ?, ?, ?)",
                planId, tenant, app, b.id(), b.schemaVersion(), DataJson.write(request), DataJson.write(steps), approval, blocked,
                actor.principalId(), Timestamp.from(created), Timestamp.from(expires));
        return new Plan(planId, b.environment().name(), b.schemaVersion(), "PENDING", approval, blocked, steps, created, expires);
    }

    public Plan getPlan(RequestActor actor, UUID tenant, UUID app, UUID planId) {
        control.authorizeAppData(actor, tenant, app, "data:read");
        var row = planRow(tenant, app, planId);
        return row.view();
    }

    public Applied apply(RequestActor actor, UUID tenant, UUID app, ApplyRequest request) {
        control.authorizeAppData(actor, tenant, app, "schema:manage");
        if (request == null || request.planId() == null) throw invalid("需要 planId", "planId");
        var stored = planRow(tenant, app, request.planId());
        if (!stored.environment.equals("dev")) throw new PlatformException(ErrorCode.CONFLICT, "prod 的迁移计划随发布执行", detail("rule", "publish_only",
                "hint", "用 …/envs/prod/publish:plan 与 publish:apply 发布"));
        return applyStored(actor, tenant, app, stored, Boolean.TRUE.equals(request.confirmDestructive()));
    }

    /**
     * Apply the prod migration of a publish plan, inside the caller's control-database transaction; the publish
     * approval covers its destructive steps. Re-applying after an interrupted commit finalizes the catalog only.
     */
    public Applied applyPublished(RequestActor actor, UUID tenant, UUID app, UUID planId) {
        control.authorizeAppData(actor, tenant, app, "schema:manage");
        var stored = planRow(tenant, app, planId);
        if (!stored.environment.equals("prod")) throw new IllegalArgumentException("Not a prod plan");
        return applyStored(actor, tenant, app, stored, true);
    }

    private Applied applyStored(RequestActor actor, UUID tenant, UUID app, PlanRow stored, boolean confirmed) {
        if (stored.status.equals("APPLIED")) return new Applied(stored.id, stored.appliedVersion, 0);
        if (Instant.now().isAfter(stored.expiresAt)) throw conflict("计划已过期，请重新生成", "plan_expired");
        if (stored.blocked) throw conflict("数据检查未通过，不能应用；修正数据后重新生成计划", "plan_blocked");
        if (stored.requiresApproval && !confirmed)
            throw conflict("计划包含需审批的变更，审批后带 confirmDestructive: true 再应用", "approval_required");
        var planRequest = DataJson.read(stored.request, PlanRequest.class);
        return tx.execute(status -> {
            data.lock(tenant);
            control.authorizeAppData(actor, tenant, app, "schema:manage");
            var locked = planRow(tenant, app, stored.id);
            if (locked.status.equals("APPLIED")) return new Applied(locked.id, locked.appliedVersion, 0);
            var b = data.reload(data.bindingFor(tenant, app, Environment.valueOf(locked.environment)));
            if (b.schemaVersion() != locked.baseVersion)
                throw conflict("表结构在生成计划后已变化，请重新生成计划", "plan_stale");
            var current = current(b);
            var result = SchemaPlanner.plan(current, planRequest, locked.id);
            if (result.ops().isEmpty()) {
                markApplied(locked.id, b.schemaVersion());
                return new Applied(locked.id, b.schemaVersion(), 0);
            }
            int version = b.schemaVersion() + 1;
            data.ownerTransaction(tenant, b, 30, c -> {
                var ctx = new SchemaDdl.Context(c, b.schema(), b.role(), locked.id, b.id(), version);
                // A committed target with an interrupted catalog update is finalized without repeating DDL.
                if (!SchemaDdl.alreadyApplied(ctx)) SchemaDdl.apply(ctx, result);
                return null;
            });
            catalog(b, result, version, locked.id, actor.principalId());
            return new Applied(locked.id, version, result.ops().size());
        });
    }

    public SchemaView export(RequestActor actor, UUID tenant, UUID app, Environment environment) {
        control.authorizeAppData(actor, tenant, app, "data:read");
        var b = data.environmentBinding(tenant, app, environment);
        var entities = new ArrayList<Definition>();
        var deprecatedEntities = new ArrayList<DeprecatedEntity>();
        var deprecatedFields = new ArrayList<DeprecatedField>();
        for (var r : data.resourcesOf(b.id())) {
            if (r.state().equals("READY")) {
                entities.add(r.definition());
                for (var d : r.physicalState().deprecatedFields()) deprecatedFields.add(new DeprecatedField(r.definition().name(), d.field(), d.since()));
            } else if (r.state().equals("DEPRECATED")) deprecatedEntities.add(new DeprecatedEntity(r.definition(), r.deprecatedSince() == null ? 0 : r.deprecatedSince()));
        }
        return new SchemaView(environment.name(), b.schema(), b.schemaVersion(), entities, deprecatedEntities, deprecatedFields);
    }

    public String types(RequestActor actor, UUID tenant, UUID app, Environment environment) {
        return TypeScript.render(export(actor, tenant, app, environment));
    }

    public static String hash(Definition definition) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(DataJson.write(DataRules.stored(definition)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private Current current(DataResourceService.Binding b) {
        var entities = new ArrayList<EntityState>();
        for (var r : data.resourcesOf(b.id())) {
            if (r.state().equals("PENDING")) throw conflict("实体 " + r.definition().name() + " 的建表请求尚未完成；重试原请求后再生成计划", "pending_resource");
            entities.add(new EntityState(r.id(), r.physical(), r.definition(), r.state().equals("DEPRECATED"), r.deprecatedSince(),
                    r.physicalState().indexes(), r.physicalState().deprecatedFields()));
        }
        return new Current(b.schemaVersion(), entities);
    }

    /** Count rows that would block data-check steps, as the schema owner inside a rolled-back savepoint. */
    private List<Step> checked(UUID tenant, DataResourceService.Binding b, Current current, Result result) {
        var tables = new HashMap<String, String>();
        for (var e : result.entities()) tables.put(e.definition().name(), e.table());
        var created = new HashSet<String>();
        var renames = new HashMap<String, Map<String, String>>();
        var added = new HashMap<String, Set<String>>();
        for (var op : result.ops()) {
            if (op instanceof CreateEntity c) created.add(c.definition().name());
            if (op instanceof RenameField r) renames.computeIfAbsent(r.entity(), k -> new HashMap<>()).put(r.to(), r.from());
            if (op instanceof AddField a) added.computeIfAbsent(a.entity(), k -> new HashSet<>()).add(a.field().name());
        }
        var queries = new LinkedHashMap<Integer, String>();
        var ops = result.ops();
        for (int i = 0; i < ops.size(); i++) {
            var op = ops.get(i);
            String sql = switch (op) {
                case AddField a when a.field().required() && !created.contains(a.entity()) -> "SELECT count(*) FROM " + tbl(b, tables.get(a.entity()));
                case SetRequired s when s.required() -> "SELECT count(*) FROM " + tbl(b, tables.get(s.entity())) + " WHERE " + col(renames, s.entity(), s.field()) + " IS NULL";
                case SetUnique u when u.unique() -> duplicates(b, tables.get(u.entity()), List.of(col(renames, u.entity(), u.field())));
                case AddIndex a when a.index().unique() && !created.contains(a.entity())
                        && a.index().fields().stream().noneMatch(f -> added.getOrDefault(a.entity(), Set.of()).contains(f)) ->
                        duplicates(b, tables.get(a.entity()), a.index().fields().stream().map(f -> col(renames, a.entity(), f)).toList());
                case EnumOptions o when !o.removed().isEmpty() -> "SELECT count(*) FROM " + tbl(b, tables.get(o.entity())) + " WHERE "
                        + col(renames, o.entity(), o.field().name()) + " IN (" + literals(o.removed()) + ")";
                default -> null;
            };
            if (sql != null) queries.put(i, sql);
        }
        var counts = new HashMap<Integer, Long>();
        if (!queries.isEmpty()) data.ownerTransaction(tenant, b, 10, c -> {
            try (var s = c.createStatement()) {
                s.execute("SAVEPOINT dsh_checks");
                for (var entry : queries.entrySet())
                    try (var r = s.executeQuery(entry.getValue())) { r.next(); counts.put(entry.getKey(), r.getLong(1)); }
                s.execute("ROLLBACK TO SAVEPOINT dsh_checks");
            }
            return null;
        });
        var steps = new ArrayList<Step>();
        for (int i = 0; i < ops.size(); i++) {
            var s = ops.get(i).step();
            steps.add(counts.containsKey(i) ? new Step(s.category(), s.action(), s.entity(), s.field(), s.detail(), counts.get(i)) : s);
        }
        return steps;
    }

    private void catalog(DataResourceService.Binding b, Result result, int version, UUID planId, UUID principal) {
        jdbc.update("UPDATE " + table("data_resources") + " SET logical_name = 't' || replace(id::text, '-', '') WHERE binding_id = ?", b.id());
        for (var op : result.ops()) if (op instanceof PurgeEntity p) jdbc.update("DELETE FROM " + table("data_resources") + " WHERE id = ? AND binding_id = ?", p.id(), b.id());
        for (var e : result.entities()) {
            jdbc.update("INSERT INTO " + table("data_resources") + " (id, tenant_id, app_id, binding_id, logical_name, physical_table, definition, definition_hash,"
                            + " state, physical, deprecated_since) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?::jsonb, ?)"
                            + " ON CONFLICT (id) DO UPDATE SET logical_name = EXCLUDED.logical_name, physical_table = EXCLUDED.physical_table,"
                            + " definition = EXCLUDED.definition, definition_hash = EXCLUDED.definition_hash, state = EXCLUDED.state,"
                            + " physical = EXCLUDED.physical, deprecated_since = EXCLUDED.deprecated_since",
                    e.id(), b.tenant(), b.app(), b.id(), e.definition().name(), e.table(), DataJson.write(e.definition()), hash(e.definition()),
                    e.deprecated() ? "DEPRECATED" : "READY", DataJson.write(new DataResourceService.Physical(e.indexes(), e.deprecatedFields())),
                    e.deprecatedSince());
        }
        jdbc.update("UPDATE " + table("data_bindings") + " SET schema_version = ? WHERE id = ?", version, b.id());
        var active = result.entities().stream().filter(e -> !e.deprecated()).map(EntityState::definition).toList();
        String snapshot = DataJson.write(active);
        jdbc.update("INSERT INTO " + table("schema_versions") + " (binding_id, version, plan_id, entities, digest, applied_by) VALUES (?, ?, ?, ?::jsonb, ?, ?)",
                b.id(), version, planId, snapshot, sha(snapshot), principal);
        markApplied(planId, version);
    }

    private void markApplied(UUID planId, int version) {
        jdbc.update("UPDATE " + table("schema_plans") + " SET status = 'APPLIED', applied_version = ?, applied_at = now() WHERE id = ?", version, planId);
    }

    private record PlanRow(UUID id, String environment, int baseVersion, String request, List<Step> steps, boolean requiresApproval,
                           boolean blocked, String status, Instant createdAt, Instant expiresAt, Integer appliedVersion) {
        Plan view() { return new Plan(id, environment, baseVersion, status, requiresApproval, blocked, steps, createdAt, expiresAt); }
    }
    private PlanRow planRow(UUID tenant, UUID app, UUID planId) {
        var rows = jdbc.query("SELECT p.*, b.environment FROM " + table("schema_plans") + " p JOIN " + table("data_bindings")
                + " b ON b.id = p.binding_id WHERE p.id = ? AND p.tenant_id = ? AND p.app_id = ?", (r, n) -> {
            int applied = r.getInt("applied_version");
            Integer appliedVersion = r.wasNull() ? null : applied;
            return new PlanRow(r.getObject("id", UUID.class), r.getString("environment"), r.getInt("base_version"),
                    r.getString("request"), List.of(DataJson.read(r.getString("steps"), Step[].class)), r.getBoolean("requires_approval"),
                    r.getBoolean("blocked"), r.getString("status"), r.getTimestamp("created_at").toInstant(), r.getTimestamp("expires_at").toInstant(),
                    appliedVersion);
        }, planId, tenant, app);
        if (rows.isEmpty()) throw new PlatformException(ErrorCode.NOT_FOUND, "计划不存在", detail("rule", "unknown_plan"));
        return rows.getFirst();
    }

    private static String col(Map<String, Map<String, String>> renames, String entity, String field) {
        return DataRules.quote(renames.getOrDefault(entity, Map.of()).getOrDefault(field, field));
    }
    private static String duplicates(DataResourceService.Binding b, String table, List<String> columns) {
        String list = String.join(", ", columns);
        String notNull = columns.stream().map(c -> c + " IS NOT NULL").collect(Collectors.joining(" AND "));
        return "SELECT count(*) FROM (SELECT " + list + " FROM " + tbl(b, table) + " WHERE " + notNull + " GROUP BY " + list + " HAVING count(*) > 1) d";
    }
    private static String literals(List<String> values) {
        return values.stream().map(v -> {
            if (!v.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid option");
            return "'" + v + "'";
        }).collect(Collectors.joining(", "));
    }
    private static String tbl(DataResourceService.Binding b, String table) { return DataRules.quote(b.schema()) + "." + DataRules.quote(table); }
    private static void devOnly(Environment environment) {
        if (environment != Environment.dev) throw new PlatformException(ErrorCode.CONFLICT, "prod 的表结构随发布迁移", detail("rule", "dev_only",
                "hint", "在 dev 生成并应用计划；prod 由 …/envs/prod/publish:plan 生成的发布计划迁移"));
    }
    private static PlatformException conflict(String message, String rule) { return new PlatformException(ErrorCode.CONFLICT, message, detail("rule", rule)); }
    private static PlatformException invalid(String message, String field) { return new PlatformException(ErrorCode.VALIDATION_ERROR, message, detail("field", field, "rule", "schema")); }
    private String table(String name) { return data.controlTable(name); }
    private static String sha(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
