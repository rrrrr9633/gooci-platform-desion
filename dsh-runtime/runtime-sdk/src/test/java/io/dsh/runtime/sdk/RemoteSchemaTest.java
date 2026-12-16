package io.dsh.runtime.sdk;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.contract.SchemaModel.*;
import io.dsh.runtime.control.*;
import io.dsh.runtime.engine.*;
import io.dsh.runtime.migration.*;
import io.dsh.runtime.persistence.*;
import java.nio.file.*;
import java.util.*;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

/** Table maintenance and queries in one application schema on the authorized remote PostgreSQL; all objects are uniquely named and dropped. */
@EnabledIfEnvironmentVariable(named = "DSH_REMOTE_PG_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RemoteSchemaTest {
    static final Set<String> SCOPES = Set.of("tenant:read", "tenant:create", "member:read", "member:write", "app:read", "app:create",
            "app:manage", "action:execute", "datasource:manage", "schema:manage", "data:read", "data:write");
    final String suffix = UUID.randomUUID().toString().replace("-", "");
    final String schema = "dsh_rt_test_m2_" + suffix;
    final String objectPrefix = "dsh_rt_test_" + suffix.substring(0, 8) + "_";
    final String tenantCode = "m2" + suffix.substring(8, 18);
    DataSource ds; JdbcTemplate jdbc; ControlService control; DataResourceService data; SchemaService schemas;
    ConnectionPools pools; Path key; UUID alice, tenant, app; RequestActor admin; BindingView binding;

    @BeforeAll void setup() throws Exception {
        String password = System.getenv("DB_MASTER_PASSWORD");
        if (password == null || password.isBlank()) throw new IllegalStateException("DB_MASTER_PASSWORD required");
        ds = new DriverManagerDataSource("jdbc:postgresql://192.168.0.223:5432/gooci_dsh_apps?stringtype=unspecified&connectTimeout=3&socketTimeout=60",
                System.getenv().getOrDefault("DB_MASTER_USERNAME", "postgres"), password);
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE SCHEMA " + DataRules.quote(schema));
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).createSchemas(false).locations("classpath:db/control").load().migrate();
        control = new ControlService(ds, schema);
        key = Files.createTempFile("dsh-m2-key-", ".bin");
        Files.setPosixFilePermissions(key, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        byte[] bytes = new byte[32]; new java.security.SecureRandom().nextBytes(bytes); Files.write(key, bytes);
        pools = new ConnectionPools();
        data = new DataResourceService(ds, schema, control, new SecretCipher(key), new DataProperties(true, key, null, objectPrefix), pools);
        schemas = new SchemaService(ds, data, control);
        alice = control.ensurePrincipal("test", suffix + "alice", "Alice");
        tenant = control.createTenant(actor(null, null), "M2 tenant", tenantCode).id();
        admin = actor(tenant, null);
        app = control.createApp(admin, tenant, "Inventory", "inventory").id();
        UUID source = data.register(admin, tenant, new DataResourceService.RegisterSource("remote", "192.168.0.223", 5432, "gooci_dsh_apps",
                System.getenv().getOrDefault("DB_MASTER_USERNAME", "postgres"), password, "disable")).id();
        binding = data.bind(admin, tenant, app, source, Environment.dev);
    }

    @AfterAll void cleanup() throws Exception {
        pools.close();
        for (String s : jdbc.queryForList("SELECT schema_name FROM " + DataRules.quote(schema) + ".data_bindings", String.class)) {
            assertTrue(s.startsWith(objectPrefix)); jdbc.execute("DROP SCHEMA IF EXISTS " + DataRules.quote(s) + " CASCADE");
        }
        var roles = new ArrayList<>(jdbc.queryForList("SELECT runtime_role FROM " + DataRules.quote(schema) + ".data_bindings", String.class));
        roles.addAll(jdbc.queryForList("SELECT owner_role FROM " + DataRules.quote(schema) + ".data_bindings", String.class));
        for (String r : roles) { assertTrue(r.startsWith(objectPrefix)); jdbc.execute("DROP ROLE IF EXISTS " + DataRules.quote(r)); }
        jdbc.execute("DROP ROLE IF EXISTS " + DataRules.quote(data.executorRole()));
        jdbc.execute("DROP SCHEMA IF EXISTS " + DataRules.quote(schema) + " CASCADE");
        Files.deleteIfExists(key);
    }

    @Test @Order(1) void createsTablesAndSupportsExtendedQueries() {
        var plan = schemas.plan(admin, tenant, app, Environment.dev, new PlanRequest(List.of(inventory("sku", "name"), orders(Kind.INTEGER, true)), null));
        assertFalse(plan.requiresApproval()); assertFalse(plan.blocked());
        assertEquals(1, schemas.apply(admin, tenant, app, new ApplyRequest(plan.id(), null)).version());
        assertEquals(objectPrefix + tenantCode + "_inventory_dev", binding.schema());
        assertEquals(List.of("inventory", "orders"), tables(), "tables are named after their entities");
        write(s -> {
            s.insert("inventory", Map.of("sku", "A-1", "name", "a_b%c", "available", 5, "price", "1.50", "category", "food", "arrived", "2026-10-01"));
            s.insert("inventory", Map.of("sku", "A-2", "name", "axbyc", "available", 3, "price", "2.25", "category", "tool", "arrived", "2026-10-15"));
            s.insert("inventory", Map.of("sku", "B-1", "name", "bolt", "available", 9, "price", "0.10", "category", "tool", "arrived", "2026-11-02"));
            return null;
        });
        var duplicate = denied(ErrorCode.CONFLICT, () -> write(s -> s.insert("inventory", Map.of("sku", "A-1", "available", 1))));
        assertEquals("sku", duplicate.details().get("field"), "the generated constraint name identifies the field");
        assertEquals(List.of("A-1"), skus(read(s -> s.select("inventory", query(cond("name", Operator.CONTAINS, "_b%"))))));
        assertEquals(List.of("A-1", "A-2"), skus(read(s -> s.select("inventory", query(cond("sku", Operator.STARTS_WITH, "A-"))))));
        assertEquals(List.of("A-2"), skus(read(s -> s.select("inventory", query(cond("arrived", Operator.BETWEEN, List.of("2026-10-02", "2026-10-31")))))));
        assertEquals(List.of("A-1"), skus(read(s -> s.select("inventory", query(cond("category", Operator.NOT_IN, List.of("tool")))))));
        var or = Map.of("or", List.of(cond("sku", Operator.EQ, "B-1"), Map.of("and", List.of(cond("category", Operator.EQ, "food"), cond("available", Operator.GTE, 5)))));
        assertEquals(List.of("A-1", "B-1"), skus(read(s -> s.select("inventory", query(or)))));
        var page = read(s -> s.page("inventory", new Query(null, List.of("sku"), List.of(new Sort("sku", false)), 2, 0, true, null)));
        assertEquals(3L, page.get("total"));
        assertEquals(2, ((List<?>) page.get("rows")).size());
        long tools = read(s -> s.count("inventory", List.of(cond("category", Operator.EQ, "tool"))));
        assertEquals(2L, tools);
        var groups = read(s -> s.aggregate("inventory", new Aggregate(null, List.of("category"),
                List.of(new Metric("count", null, "n"), new Metric("sum", "available", "stock"), new Metric("avg", "price", "avg_price")))));
        assertEquals("tool", groups.get(1).get("category"));
        assertEquals(2L, groups.get(1).get("n"));
        assertEquals("12.00000000", groups.get(1).get("stock"));
        assertEquals("1.17500000", groups.get(1).get("avg_price"));
        var inventoryId = (String) read(s -> s.select("inventory", query(cond("sku", Operator.EQ, "A-1")))).getFirst().get("id");
        write(s -> s.insert("orders", Map.of("inventory", inventoryId, "quantity", 2, "status", "draft")));
        var expanded = read(s -> s.select("orders", new Query(null, null, null, null, null, null, Map.of("inventory", List.of("sku")))));
        assertEquals("A-1", ((Map<?, ?>) expanded.getFirst().get("inventory")).get("sku"));
        assertNotNull(expanded.getFirst().get("updated_at"));
        assertFalse(expanded.getFirst().containsKey("updated_by"), "rows carry no platform user");
        assertEquals("enum", denied(ErrorCode.VALIDATION_ERROR, () -> write(s -> s.insert("orders",
                Map.of("inventory", inventoryId, "quantity", 1, "status", "shipped")))).details().get("rule"));
        assertEquals("ref_missing", denied(ErrorCode.VALIDATION_ERROR, () -> write(s -> s.insert("orders",
                Map.of("inventory", UUID.randomUUID().toString(), "quantity", 1, "status", "draft")))).details().get("rule"));
        var referenced = denied(ErrorCode.CONFLICT, () -> write(s -> s.delete("inventory", List.of(cond("sku", Operator.EQ, "A-1")))));
        assertEquals("referenced", referenced.details().get("rule"));
        assertTrue(referenced.getMessage().contains("orders"), referenced.getMessage());
        Object level4 = Map.of("and", List.of(cond("sku", Operator.EQ, "x")));
        Object level3 = Map.of("or", List.of(level4));
        Object level2 = Map.of("and", List.of(level3));
        Object level1 = Map.of("or", List.of(level2));
        assertEquals("where_depth", denied(ErrorCode.VALIDATION_ERROR, () -> read(s -> s.select("inventory", query(level1)))).details().get("rule"));
    }

    @Test @Order(2) void migrationsPreserveDataAndEnforceChecksAndApprovals() {
        var withRemark = inventory("sku", "name", new Field("remark", Kind.TEXT, false, true, true, false));
        applied(new PlanRequest(List.of(withRemark, orders(Kind.INTEGER, true)), null), false);
        assertNull(read(s -> s.select("inventory", query(cond("sku", Operator.EQ, "A-1")))).getFirst().get("remark"));
        var requireRemark = inventory("sku", "name", new Field("remark", Kind.TEXT, true, true, true, false));
        var blocked = schemas.plan(admin, tenant, app, Environment.dev, new PlanRequest(List.of(requireRemark, orders(Kind.INTEGER, true)), null));
        assertTrue(blocked.blocked());
        assertEquals(3L, blocked.steps().stream().filter(s -> s.action().equals("set_required")).findFirst().orElseThrow().violations());
        assertEquals("plan_blocked", denied(ErrorCode.CONFLICT, () -> schemas.apply(admin, tenant, app, new ApplyRequest(blocked.id(), true))).details().get("rule"));
        write(s -> s.update("inventory", Map.of("remark", "ok"), Map.of("field", "available", "op", "GTE", "value", 0)));
        applied(new PlanRequest(List.of(requireRemark, orders(Kind.INTEGER, true)), null), false);

        var renamed = inventory("sku", "title", new Field("remark", Kind.TEXT, true, true, true, false));
        var renamePlan = schemas.plan(admin, tenant, app, Environment.dev, new PlanRequest(List.of(renamed, orders(Kind.INTEGER, true)), null));
        assertTrue(renamePlan.requiresApproval());
        assertEquals("approval_required", denied(ErrorCode.CONFLICT, () -> schemas.apply(admin, tenant, app, new ApplyRequest(renamePlan.id(), false))).details().get("rule"));
        schemas.apply(admin, tenant, app, new ApplyRequest(renamePlan.id(), true));
        assertEquals("a_b%c", read(s -> s.select("inventory", query(cond("sku", Operator.EQ, "A-1")))).getFirst().get("title"));

        var duplicates = schemas.plan(admin, tenant, app, Environment.dev, new PlanRequest(List.of(
                inventory("sku", "title", new Field("remark", Kind.TEXT, true, true, true, true)), orders(Kind.INTEGER, true)), null));
        assertTrue(duplicates.blocked(), "remark is 'ok' on every row");
        var enumRemoval = schemas.plan(admin, tenant, app, Environment.dev, new PlanRequest(List.of(renamed,
                orders(Kind.INTEGER, true, "approved")), null));
        assertTrue(enumRemoval.blocked() && enumRemoval.requiresApproval());

        applied(new PlanRequest(List.of(renamed, orders(Kind.DECIMAL, true)), null), false);
        assertEquals("2.00000000", read(s -> s.select("orders", Query.all())).getFirst().get("quantity"));

        write(s -> s.update("orders", Map.of("note", "first"), Map.of("field", "status", "op", "EQ", "value", "draft")));
        var withoutNote = orders(Kind.DECIMAL, false);
        int deprecatedAt = applied(new PlanRequest(List.of(renamed, withoutNote), null), true);
        assertEquals("unknown_field", denied(ErrorCode.VALIDATION_ERROR, () -> read(s -> s.select("orders", new Query(null, List.of("note"), null, null, null)))).details().get("rule"));
        assertEquals(deprecatedAt, schemas.export(admin, tenant, app, Environment.dev).deprecatedFields().getFirst().since());
        write(s -> s.update("orders", Map.of("status", "approved"), Map.of("field", "status", "op", "EQ", "value", "draft")));
        applied(new PlanRequest(List.of(renamed, orders(Kind.DECIMAL, true)), null), false);
        assertEquals("first", read(s -> s.select("orders", Query.all())).getFirst().get("note"), "restored field keeps its data");
        applied(new PlanRequest(List.of(renamed, withoutNote), null), true);
        applied(new PlanRequest(List.of(renamed, withoutNote), List.of("orders.note")), true);
        var table = jdbc.queryForObject("SELECT physical_table FROM " + DataRules.quote(schema) + ".data_resources WHERE logical_name = 'orders'", String.class);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema = ? AND table_name = ? AND column_name = 'note'",
                Integer.class, binding.schema(), table));

        var first = schemas.plan(admin, tenant, app, Environment.dev, new PlanRequest(List.of(renamed, withoutNote,
                new Definition("tags", List.of(new Field("label", Kind.TEXT, true, true, true, false)))), null));
        var second = schemas.plan(admin, tenant, app, Environment.dev, new PlanRequest(List.of(renamed, withoutNote), null));
        schemas.apply(admin, tenant, app, new ApplyRequest(first.id(), false));
        assertEquals("plan_stale", denied(ErrorCode.CONFLICT, () -> schemas.apply(admin, tenant, app, new ApplyRequest(second.id(), true))).details().get("rule"));

        var stock = new Definition("stock", renamed.fields(), null, renamed.indexes(), "inventory");
        var ordersToStock = retarget(withoutNote, "stock");
        applied(new PlanRequest(List.of(stock, ordersToStock, new Definition("tags",
                List.of(new Field("label", Kind.TEXT, true, true, true, false)))), null), true);
        assertEquals(List.of("orders", "stock", "tags"), tables(), "renaming an entity renames its table");
        var viaStock = read(s -> s.select("orders", new Query(null, null, null, null, null, null, Map.of("inventory", List.of("sku")))));
        assertEquals("A-1", ((Map<?, ?>) viaStock.getFirst().get("inventory")).get("sku"));
        assertEquals(3L, (long) read(s -> s.count("stock", null)), "rows survive the table rename");
        var swapped = schemas.export(admin, tenant, app, Environment.dev).entities();
        var tags = swapped.stream().filter(d -> d.name().equals("tags")).findFirst().orElseThrow();
        var orders = swapped.stream().filter(d -> d.name().equals("orders")).findFirst().orElseThrow();
        applied(new PlanRequest(List.of(stock, new Definition("tags", orders.fields(), orders.label(), orders.indexes(), "orders"),
                new Definition("orders", tags.fields(), tags.label(), tags.indexes(), "tags")), null), true);
        assertEquals(List.of("orders", "stock", "tags"), tables(), "two entities can swap names");
        assertEquals("A-1", ((Map<?, ?>) read(s -> s.select("tags", new Query(null, null, null, null, null, null, Map.of("inventory", List.of("sku"))))).getFirst().get("inventory")).get("sku"));
        applied(new PlanRequest(List.of(stock, new Definition("orders", orders.fields(), orders.label(), orders.indexes(), "tags"),
                new Definition("tags", tags.fields(), tags.label(), tags.indexes(), "orders")), null), true);
        assertEquals("A-1", ((Map<?, ?>) read(s -> s.select("orders", new Query(null, null, null, null, null, null, Map.of("inventory", List.of("sku"))))).getFirst().get("inventory")).get("sku"));
    }

    @Test @Order(4) void functionsUseDecimalTimeAggregatesAndRolledBackSeeds() {
        var access = data.executionAccess(admin, tenant, app, Environment.dev);
        var source = """
                export default function (ctx) {
                  const total = ctx.decimal.add('0.1', '0.2');
                  const share = ctx.decimal.div('10', 3, 2);
                  const tags = ctx.db.count('tags');
                  const page = ctx.db.select('tags', {where: {field: 'label', op: 'STARTS_WITH', value: 'seed'}, withTotal: true});
                  const byLabel = ctx.db.aggregate('tags', {groupBy: ['label'], metrics: [{fn: 'count', as: 'n'}]});
                  return {total, share, cmp: ctx.decimal.cmp('1.0', 1), tags, total2: page.total, groups: byLabel.length,
                          today: ctx.time.today(), next: ctx.time.addMonths('2026-01-31', 1), days: ctx.time.diffDays('2026-10-01', '2026-10-29'),
                          start: ctx.time.startOfDay('2026-10-29'), noUser: ctx.user === undefined};
                }
                """;
        var seed = Map.<String, List<Map<String, Object>>>of("tags", List.of(Map.of("label", "seed-1"), Map.of("label", "seed-2")));
        var outcome = new FunctionRunner(pools).run(new FunctionRunner.Invocation(source, "functions/report.mjs", JsonCodec.parse("{}"),
                new ExecutionIdentity(tenant.toString(), app.toString(), "dev", UUID.randomUUID().toString()),
                java.time.ZoneId.of("Asia/Shanghai"), ExecutionLimits.defaults(), access, true, seed));
        assertEquals("SUCCEEDED", outcome.status(), String.valueOf(outcome.error()));
        var r = outcome.result();
        assertEquals("0.3", r.get("total").asText());
        assertEquals("3.33", r.get("share").asText());
        assertEquals(0, r.get("cmp").asInt());
        assertEquals(2, r.get("tags").asInt());
        assertEquals(2, r.get("total2").asInt());
        assertEquals(2, r.get("groups").asInt());
        assertEquals(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString(), r.get("today").asText());
        assertEquals("2026-02-28", r.get("next").asText());
        assertEquals(28, r.get("days").asInt());
        assertEquals("2026-10-28T16:00:00Z", r.get("start").asText());
        assertTrue(r.get("noUser").asBoolean(), "functions have no platform end user");
        assertEquals(List.of("seed.insert", "seed.insert"), outcome.trace().stream().limit(2).map(InvocationJournal.TraceEntry::op).toList());
        long remaining = read(s -> s.count("tags", null));
        assertEquals(0L, remaining, "seed rows roll back with the dry run");
        var bad = new FunctionRunner(pools).run(new FunctionRunner.Invocation("export default (ctx) => ctx.decimal.div('1', 0)", "functions/bad.mjs",
                JsonCodec.parse("{}"), new ExecutionIdentity(tenant.toString(), app.toString(), "dev", "x"), java.time.ZoneId.of("UTC"),
                ExecutionLimits.defaults(), access, true, null));
        assertEquals("SCRIPT", bad.error().category());
        assertTrue(bad.error().message().contains("除数不能为 0"), bad.error().message());
    }

    @Test @Order(5) void exportAndTypesDescribeTheApplicationSchema() {
        var view = schemas.export(admin, tenant, app, Environment.dev);
        assertEquals(binding.schema(), view.schema());
        String types = schemas.types(admin, tenant, app, Environment.dev);
        assertTrue(types.contains("export interface Tags extends SystemFields"), types);
        assertTrue(types.contains("inventory: string; // REF stock"), types);
        assertFalse(types.contains("_users") || types.contains("updated_by"), types);
    }

    private int applied(PlanRequest request, boolean confirm) {
        var plan = schemas.plan(admin, tenant, app, Environment.dev, request);
        assertFalse(plan.blocked(), () -> String.valueOf(plan.steps()));
        return schemas.apply(admin, tenant, app, new ApplyRequest(plan.id(), confirm)).version();
    }
    private static Definition inventory(String sku, String name, Field... extra) {
        var fields = new ArrayList<Field>(List.of(
                new Field(sku, Kind.TEXT, true, true, true, true),
                new Field(name, Kind.TEXT, false, true, true, false, null, null, null, name.equals("name") ? null : "name"),
                new Field("available", Kind.INTEGER, true, true, true, false),
                new Field("price", Kind.DECIMAL, false, true, true, false),
                new Field("category", Kind.ENUM, false, true, true, false, "类别", List.of(new Option("food", "食品"), new Option("tool", "工具")), null, null),
                new Field("arrived", Kind.DATE, false, true, true, false)));
        fields.addAll(List.of(extra));
        return new Definition("inventory", fields, "库存", List.of(new Index(List.of("category"), false)), null);
    }
    private static Definition orders(Kind quantity, boolean note, String... statuses) {
        var options = (statuses.length == 0 ? List.of("draft", "approved") : List.of(statuses)).stream().map(v -> new Option(v, v)).toList();
        var fields = new ArrayList<Field>(List.of(
                new Field("inventory", Kind.REF, true, true, true, false, null, null, "inventory", null),
                new Field("quantity", quantity, true, true, true, false),
                new Field("status", Kind.ENUM, true, true, true, false, null, options, null, null)));
        if (note) fields.add(new Field("note", Kind.TEXT, false, true, true, false));
        return new Definition("orders", fields);
    }
    private static Definition retarget(Definition d, String target) {
        return new Definition(d.name(), d.fields().stream().map(f -> f.type() == Kind.REF && f.target().equals("inventory")
                ? new Field(f.name(), f.type(), f.required(), f.readable(), f.writable(), f.unique(), f.label(), f.options(), target, null) : f).toList());
    }
    private List<String> tables() {
        return jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = ? AND table_name NOT LIKE '\\_dsh\\_%' ORDER BY table_name",
                String.class, binding.schema());
    }
    private static Map<String, Object> cond(String field, Operator op, Object value) { return Map.of("field", field, "op", op.name(), "value", value); }
    private static Query query(Object where) { return new Query(where, null, List.of(new Sort("sku", false)), null, null); }
    private static List<Object> skus(List<Map<String, Object>> rows) { return rows.stream().map(r -> r.get("sku")).toList(); }
    private <T> T write(java.util.function.Function<BusinessSession, T> work) { return data.execute(admin, tenant, app, binding.id(), true, work); }
    private <T> T read(java.util.function.Function<BusinessSession, T> work) { return data.execute(admin, tenant, app, binding.id(), false, work); }
    private RequestActor actor(UUID tenant, UUID app) { return new RequestActor(alice, "test", tenant, app, SCOPES); }
    private static PlatformException denied(ErrorCode code, Runnable work) {
        var error = assertThrows(PlatformException.class, work::run);
        assertEquals(code, error.code(), error.getMessage());
        return error;
    }
}
