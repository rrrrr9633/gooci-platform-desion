package io.dsh.runtime.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * M4 over HTTP against the authorized remote PostgreSQL: publish the dev revision to prod, call it as the DSH service
 * for a publish link, rename in dev and publish again with prod data kept, roll back, and the token boundaries.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "DSH_REMOTE_PG_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RemotePublishIntegrationTest {
    private static final String SCHEMA = "dsh_rt_test_m4_" + UUID.randomUUID().toString().replace("-", "");
    private static final String DATA_PREFIX = "dsh_rt_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + "_";
    private static final TestKeys KEYS = new TestKeys();
    private static final String SHA = "0".repeat(63);
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    @LocalServerPort int port;
    @Autowired DataSource dataSource;
    @Autowired io.dsh.runtime.persistence.ConnectionPools businessPools;
    UUID tenant, app, other, firstRelease;
    String appPath;

    static final Map<String, String> V1 = Map.of(
            "seedInventory", "export default (ctx, input) => ctx.db.insert('inventory', {sku: input.sku, available: input.available});",
            "createOrder", """
                    export default function (ctx, input) {
                      const ok = ctx.db.decrementIfEnough('inventory', [{field: 'sku', op: 'EQ', value: input.sku}], 'available', input.qty);
                      if (ok !== 1) ctx.fail('INSUFFICIENT_STOCK', '库存不足');
                      return {orderId: ctx.db.insert('orders', {sku: input.sku, qty: input.qty}).id};
                    }
                    """,
            "broken", "export default function (ctx, input) {\n  return input.missing.value;\n}\n");
    static final Map<String, String> V2 = Map.of(
            "seedInventory", "export default (ctx, input) => ctx.db.insert('stock', {sku: input.sku, available: input.available});",
            "createOrder", """
                    export default function (ctx, input) {
                      const ok = ctx.db.decrementIfEnough('stock', [{field: 'sku', op: 'EQ', value: input.sku}], 'available', input.quantity);
                      if (ok !== 1) ctx.fail('INSUFFICIENT_STOCK', '库存不足');
                      return {orderId: ctx.db.insert('orders', {sku: input.sku, quantity: input.quantity}).id, version: 2};
                    }
                    """,
            "broken", "export default function (ctx, input) {\n  return input.missing.value;\n}\n");

    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://" + env("DB_MASTER_HOST", "192.168.0.223") + ":" + env("DB_MASTER_PORT", "5432") + "/" + env("DB_MASTER_DATABASE", "gooci_dsh_apps") + "?stringtype=unspecified");
        registry.add("spring.datasource.username", () -> env("DB_MASTER_USERNAME", "postgres"));
        registry.add("spring.datasource.password", () -> {
            String password = System.getenv("DB_MASTER_PASSWORD");
            if (password == null || password.isBlank()) throw new IllegalStateException("Remote integration tests require DB_MASTER_PASSWORD");
            return password;
        });
        registry.add("dsh.control.schema", () -> SCHEMA);
        registry.add("dsh.data.enabled", () -> true);
        registry.add("dsh.data.master-key-path", () -> KEYS.path("data-master.key"));
        registry.add("dsh.data.object-prefix", () -> DATA_PREFIX);
        registry.add("dsh.dispatch.enabled", () -> true);
        registry.add("dsh.dispatch.deadline-ms", () -> 3000);
        // Two Worker processes with the default slots serve every application of the test.
        registry.add("dsh.dispatch.workers", () -> 2);
        var command = TestKeys.workerCommand();
        for (int i = 0; i < command.size(); i++) { String value = command.get(i); registry.add("dsh.dispatch.worker-command[" + i + "]", () -> value); }
        registry.add("runtime.auth.issuer", () -> "https://runtime.test");
        registry.add("runtime.auth.audience", () -> "lowcode-management-api");
        registry.add("runtime.auth.token-endpoint-audience", () -> TestKeys.TOKEN_ENDPOINT);
        registry.add("runtime.auth.subject-audience", () -> TestKeys.SUBJECT_AUDIENCE);
        registry.add("runtime.auth.signing-private-key-path", () -> KEYS.path("platform-private.pem"));
        registry.add("runtime.auth.signing-public-key-path", () -> KEYS.path("platform-public.pem"));
        registry.add("runtime.auth.signing-key-id", () -> "test-key");
        registry.add("runtime.auth.access-token-ttl-seconds", () -> 300);
        registry.add("runtime.auth.clients.dsh-test.public-key-path", () -> KEYS.path("client-public.pem"));
        registry.add("runtime.auth.clients.dsh-test.subject-issuer", () -> "dsh");
        registry.add("runtime.auth.clients.dsh-test.allowed-scopes", () -> String.join(",", TestKeys.SCOPES));
        registry.add("runtime.auth.subject-issuers.dsh.issuer", () -> TestKeys.SUBJECT_ISSUER);
        registry.add("runtime.auth.subject-issuers.dsh.public-key-path", () -> KEYS.path("subject-public.pem"));
    }

    @BeforeAll void provision() throws Exception {
        tenant = id(request("POST", "/v1/tenants", exchange("m4-owner", null, null), "{\"name\":\"M4\",\"code\":\"mfour\"}"));
        String owner = owner();
        app = id(request("POST", "/v1/tenants/" + tenant + "/apps", owner, "{\"name\":\"Shop\",\"code\":\"shop\"}"));
        other = id(request("POST", "/v1/tenants/" + tenant + "/apps", owner, "{\"name\":\"Other\",\"code\":\"other\"}"));
        appPath = "/v1/tenants/" + tenant + "/apps/" + app;
        var registration = new HashMap<String, Object>();
        registration.put("name", "authorized remote"); registration.put("host", "192.168.0.223"); registration.put("port", 5432);
        registration.put("database", "gooci_dsh_apps"); registration.put("username", env("DB_MASTER_USERNAME", "postgres"));
        registration.put("password", System.getenv("DB_MASTER_PASSWORD")); registration.put("sslMode", "disable");
        UUID source = id(request("POST", "/v1/tenants/" + tenant + "/datasources", owner, json.writeValueAsString(registration)));
        for (String env : List.of("dev", "prod")) {
            var binding = request("POST", appPath + "/bindings", owner, json.writeValueAsString(Map.of("datasourceId", source, "environment", env)));
            assertEquals(200, binding.statusCode(), binding.body());
        }
        schema("""
                {"entities":[
                  {"name":"inventory","fields":[{"name":"sku","type":"TEXT","required":true,"unique":true},{"name":"available","type":"INTEGER","required":true}]},
                  {"name":"orders","fields":[{"name":"sku","type":"TEXT","required":true},{"name":"qty","type":"INTEGER","required":true},{"name":"note","type":"TEXT"}]}]}""");
        revision(V1);
    }

    @AfterAll void cleanOwnSchema() throws Exception {
        assertTrue(SCHEMA.matches("dsh_rt_test_m4_[a-f0-9]{32}"));
        businessPools.close();
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        var managed = jdbc.queryForList("SELECT schema_name FROM \"" + SCHEMA + "\".data_bindings", String.class);
        var roles = new ArrayList<>(jdbc.queryForList("SELECT runtime_role FROM \"" + SCHEMA + "\".data_bindings", String.class));
        roles.addAll(jdbc.queryForList("SELECT owner_role FROM \"" + SCHEMA + "\".data_bindings", String.class));
        for (String name : managed) { assertTrue(name.startsWith(DATA_PREFIX)); jdbc.execute("DROP SCHEMA IF EXISTS \"" + name + "\" CASCADE"); }
        for (String name : roles) { assertTrue(name.startsWith(DATA_PREFIX)); jdbc.execute("DROP ROLE IF EXISTS \"" + name + "\""); }
        // The shared login role of this test's runtime (M5), created with the first binding.
        jdbc.execute("DROP ROLE IF EXISTS \"" + DATA_PREFIX + "exec\"");
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS \"" + SCHEMA + "\" CASCADE");
        } finally { KEYS.clean(); }
    }

    @Test @Order(1) void nothingIsCallableBeforePublishing() throws Exception {
        var call = call("seedInventory", Map.of("sku", "A", "available", 5), service(app));
        assertEquals(404, call.statusCode(), call.body());
        assertEquals("not_published", json.readTree(call.body()).at("/details/rule").asText());
        assertEquals(404, request("GET", appPath + "/envs/prod/release", owner(), null).statusCode());
    }

    @Test @Order(2) void publishPlansAreValidatedAndNeedConfirmation() throws Exception {
        String owner = owner();
        String dev = json.readTree(request("GET", appPath + "/envs/dev/revision", owner, null).body()).get("id").asText();
        var missingPage = request("POST", appPath + "/envs/prod/publish:plan", owner, publishBody(dev, List.of("main.js")));
        assertEquals(400, missingPage.statusCode(), missingPage.body());
        var unsafe = request("POST", appPath + "/envs/prod/publish:plan", owner, publishBody(dev, List.of("index.html", "../secret.js")));
        assertEquals("pages[1].path", json.readTree(unsafe.body()).at("/details/path").asText(), unsafe.body());
        var stale = request("POST", appPath + "/envs/prod/publish:plan", owner, publishBody(UUID.randomUUID().toString(), pages()));
        assertEquals("revision_stale", json.readTree(stale.body()).at("/details/rule").asText(), stale.body());
        var unknown = request("POST", appPath + "/envs/prod/publish:plan", owner, "{\"revisionId\":\"" + dev + "\",\"pages\":[],\"dryRun\":true}");
        assertEquals(400, unknown.statusCode(), "strict body");

        var plan = plan(owner, dev);
        assertEquals("PUBLISH", plan.get("kind").asText());
        assertFalse(plan.get("blocked").asBoolean()); assertFalse(plan.get("unchanged").asBoolean());
        assertEquals(List.of("create_entity:inventory", "create_entity:orders"), stepNames(plan).stream().filter(s -> s.startsWith("create")).toList());
        assertEquals(3, plan.at("/functions/added").size());
        assertTrue(plan.get("warnings").toString().contains("首次发布"), plan.toString());
        var unconfirmed = request("POST", appPath + "/envs/prod/publish:apply", owner, "{\"planId\":\"" + plan.get("id").asText() + "\"}");
        assertEquals("approval_required", json.readTree(unconfirmed.body()).at("/details/rule").asText(), unconfirmed.body());
        // Publishing is for the application OWNER only.
        String editorPrincipal = principal("m4-editor");
        assertEquals(201, request("POST", "/v1/tenants/" + tenant + "/members", owner, "{\"principalId\":\"" + editorPrincipal + "\",\"role\":\"MEMBER\"}").statusCode());
        assertEquals(204, request("PUT", appPath + "/grants/" + editorPrincipal, owner, "{\"role\":\"EDITOR\"}").statusCode());
        assertEquals(403, request("POST", appPath + "/envs/prod/publish:apply", exchange("m4-editor", tenant, app), confirm(plan)).statusCode());

        var release = apply(owner, plan);
        assertEquals(1, release.get("number").asInt());
        assertTrue(release.get("current").asBoolean());
        assertEquals(2, release.get("pageCount").asInt());
        firstRelease = UUID.fromString(release.get("id").asText());
        assertEquals(release.get("id"), apply(owner, plan).get("id"), "applying an applied plan returns its release");
        var schema = json.readTree(request("GET", appPath + "/envs/prod/schema", owner, null).body());
        assertEquals(DATA_PREFIX + "mfour_shop_prod", schema.get("schema").asText());
        assertEquals(2, schema.get("entities").size());
        assertEquals(dev, json.readTree(request("GET", appPath + "/envs/prod/revision", owner, null).body()).get("id").asText());
    }

    @Test @Order(3) void publishLinkCallsUseProdOnlyThroughTheServiceIdentity() throws Exception {
        String service = service(app);
        assertEquals("SUCCEEDED", body(call("seedInventory", Map.of("sku", "A", "available", 5), service)).get("status").asText());
        var created = body(call("createOrder", Map.of("sku", "A", "qty", 2), service));
        assertEquals("SUCCEEDED", created.get("status").asText(), created.toString());
        assertTrue(created.has("executionId") && created.at("/result/orderId").isTextual());
        assertFalse(created.has("trace") || created.has("logs") || created.has("timing"), "no diagnostics on the link: " + created);
        var business = body(call("createOrder", Map.of("sku", "A", "qty", 9), service));
        assertEquals("FAILED", business.get("status").asText());
        assertEquals("INSUFFICIENT_STOCK", business.at("/error/code").asText());
        assertEquals("库存不足", business.at("/error/message").asText());
        var broken = body(call("broken", Map.of(), service));
        assertEquals("SCRIPT", broken.at("/error/category").asText());
        assertEquals("函数执行失败", broken.at("/error/message").asText());
        assertFalse(broken.toString().contains("broken.mjs") || broken.has("trace"), "no source location: " + broken);
        assertEquals(400, call("createOrder", Map.of(), service, "{\"input\":{},\"dryRun\":true}").statusCode(), "prod calls never dry-run");

        // Prod data is separate from dev.
        assertEquals(1, body(prodQuery("orders", Map.of(), service)).get("rows").size());
        var devRows = request("POST", appPath + "/envs/dev/data/orders:query", owner(), "{\"query\":{}}");
        assertEquals(0, json.readTree(devRows.body()).get("rows").size(), devRows.body());
        var closed = prodQuery("inventory", Map.of(), service);
        assertEquals(403, closed.statusCode());
        assertEquals("page_read", json.readTree(closed.body()).at("/details/rule").asText());

        // Developers cannot reach prod calls; the service token cannot reach anything else.
        var developer = call("seedInventory", Map.of("sku", "B", "available", 1), owner());
        assertEquals(403, developer.statusCode());
        assertEquals("service_only", json.readTree(developer.body()).at("/details/rule").asText());
        assertEquals(403, prodQuery("orders", Map.of(), owner()).statusCode());
        assertEquals(401, request("POST", appPath + "/envs/dev/functions/seedInventory:run", service, "{\"input\":{}}").statusCode());
        assertEquals(401, request("GET", appPath + "/envs/prod/releases", service, null).statusCode());
        assertEquals(401, request("POST", appPath + "/envs/prod/publish:plan", service, "{}").statusCode());
        assertEquals(403, call("seedInventory", Map.of(), service(other)).statusCode(), "token of another app");
        assertEquals(404, call("seedInventory", Map.of(), service(other), "{\"input\":{}}", other).statusCode(), "other app is not published");
    }

    @Test @Order(4) void renamesInDevArePublishedAsRenamesAndProdDataIsKept() throws Exception {
        String owner = owner();
        schema("""
                {"entities":[
                  {"name":"stock","renamedFrom":"inventory","fields":[{"name":"sku","type":"TEXT","required":true,"unique":true},{"name":"available","type":"INTEGER","required":true}]},
                  {"name":"orders","fields":[{"name":"sku","type":"TEXT","required":true},{"name":"quantity","renamedFrom":"qty","type":"INTEGER","required":true},{"name":"note","type":"TEXT"}]}]}""");
        revision(V2);
        String dev = json.readTree(request("GET", appPath + "/envs/dev/revision", owner, null).body()).get("id").asText();
        var plan = plan(owner, dev);
        var steps = stepNames(plan);
        assertTrue(steps.contains("rename_entity:stock") && steps.contains("rename_field:orders.quantity"), steps.toString());
        assertTrue(steps.stream().noneMatch(s -> s.startsWith("create_entity") || s.startsWith("deprecate")), steps.toString());
        assertEquals(List.of("createOrder", "seedInventory"), names(plan.at("/functions/changed")));
        assertEquals(1, plan.get("baseReleaseNumber").asInt());
        assertTrue(plan.get("warnings").toString().contains("重命名"), plan.toString());
        assertEquals(2, apply(owner, plan).get("number").asInt());
        var orders = body(prodQuery("orders", Map.of(), service(app))).get("rows");
        assertEquals(1, orders.size());
        assertEquals(2, orders.get(0).get("quantity").asInt(), "renamed column keeps its data: " + orders);
        var v2 = body(call("createOrder", Map.of("sku", "A", "quantity", 1), service(app)));
        assertEquals(2, v2.at("/result/version").asInt(), v2.toString());
        // Unchanged content is not a release.
        var again = plan(owner, dev);
        assertTrue(again.get("unchanged").asBoolean(), again.toString());
        assertEquals("nothing_to_publish", json.readTree(request("POST", appPath + "/envs/prod/publish:apply", owner, confirm(again)).body()).at("/details/rule").asText());
    }

    @Test @Order(5) void rollbackRestoresContentNotTablesAndStalePlansFail() throws Exception {
        String owner = owner();
        var rollback = json.readTree(created(request("POST", appPath + "/envs/prod/rollback:plan", owner, "{\"releaseId\":\"" + firstRelease + "\"}")).body());
        assertEquals("ROLLBACK", rollback.get("kind").asText());
        assertEquals(1, rollback.get("rollbackOfNumber").asInt());
        assertTrue(rollback.get("warnings").toString().contains("rename_entity stock"), rollback.toString());
        var release = apply(owner, rollback);
        assertEquals(3, release.get("number").asInt());
        assertEquals("ROLLBACK", release.get("kind").asText());
        assertEquals(1, release.get("rollbackOfNumber").asInt());
        // Release 1's functions run against the renamed tables: the failure is a data error, not a crash.
        var old = body(call("createOrder", Map.of("sku", "A", "qty", 1), service(app)));
        assertEquals("FAILED", old.get("status").asText(), old.toString());
        assertEquals("数据操作失败", old.at("/error/message").asText(), old.toString());

        String dev = json.readTree(request("GET", appPath + "/envs/dev/revision", owner, null).body()).get("id").asText();
        var first = plan(owner, dev);
        var second = plan(owner, dev);
        assertEquals(List.of(), stepNames(second), "prod tables already follow dev");
        assertEquals(4, apply(owner, second).get("number").asInt());
        var stale = request("POST", appPath + "/envs/prod/publish:apply", owner, confirm(first));
        assertEquals("plan_stale", json.readTree(stale.body()).at("/details/rule").asText(), stale.body());

        var releases = json.readTree(request("GET", appPath + "/envs/prod/releases", owner, null).body());
        assertEquals(List.of(4, 3, 2, 1), java.util.stream.StreamSupport.stream(releases.spliterator(), false).map(r -> r.get("number").asInt()).toList());
        assertTrue(releases.get(0).get("current").asBoolean());
        assertFalse(releases.get(1).get("current").asBoolean());
        assertEquals("shop", releases.get(0).at("/manifest/code").asText());
    }

    @Test @Order(6) void physicallyDeleteApplicationWithRetryIsolationAndSharedContent() throws Exception {
        String owner = owner(), otherPath = "/v1/tenants/" + tenant + "/apps/" + other;
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        String prefix = "\"" + SCHEMA + "\".";
        UUID source = jdbc.queryForObject("SELECT id FROM " + prefix + "data_sources WHERE tenant_id=?", UUID.class, tenant);
        for (String environment : List.of("dev", "prod")) {
            var bound = request("POST", otherPath + "/bindings", owner, json.writeValueAsString(Map.of("datasourceId", source, "environment", environment)));
            assertEquals(200, bound.statusCode(), bound.body());
        }
        var manifest = Map.of("code", "other", "name", "Other", "pages", List.of(Map.of("path", "index.html", "title", "首页")),
                "functions", Map.of("broken", Map.of()), "entities", Map.of());
        String otherRevision = id(request("POST", otherPath + "/envs/dev/revisions", owner,
                json.writeValueAsString(Map.of("manifest", manifest, "functions", Map.of("broken", V1.get("broken")))))).toString();
        assertEquals(201, request("POST", otherPath + "/envs/prod/publish:plan", owner, publishBody(otherRevision, pages())).statusCode());
        var artifacts = body(request("GET", appPath + "/deletion-artifacts", owner, null));
        assertFalse(artifacts.get("pageDigests").isEmpty());
        assertEquals(artifacts.get("pageDigests"), artifacts.get("retainedPageDigests"), "shared page snapshots remain referenced by the other app");
        String editor = exchange("m4-editor", tenant, app), publishedToken = service(app);
        assertEquals(403, request("DELETE", appPath, editor, null).statusCode());
        assertEquals(403, request("DELETE", appPath, exchange("m4-owner", tenant, other), null).statusCode());
        assertEquals(403, request("GET", appPath + "/deletion-artifacts", editor, null).statusCode());
        assertNotEquals(204, request("DELETE", appPath, publishedToken, null).statusCode());

        var bindings = jdbc.queryForList("SELECT id,schema_name,owner_role,runtime_role FROM " + prefix + "data_bindings WHERE app_id=? ORDER BY environment", app);
        var revisions = jdbc.queryForList("SELECT id FROM " + prefix + "app_revisions WHERE app_id=?", UUID.class, app);
        String devSchema = bindings.get(0).get("schema_name").toString(), prodSchema = bindings.get(1).get("schema_name").toString();
        assertTrue(devSchema.startsWith(DATA_PREFIX)); assertTrue(prodSchema.startsWith(DATA_PREFIX));
        // A colliding schema marker must be refused. Dev has already been cleaned; the catalog remains for retry.
        jdbc.update("UPDATE \"" + prodSchema + "\"._dsh_app SET app_id=?", UUID.randomUUID());
        var refused = request("DELETE", appPath, owner, null);
        assertEquals(409, refused.statusCode(), refused.body());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM pg_namespace WHERE nspname=?", Integer.class, devSchema));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM pg_namespace WHERE nspname=?", Integer.class, prodSchema));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM " + prefix + "apps WHERE id=?", Integer.class, app));
        jdbc.update("UPDATE \"" + prodSchema + "\"._dsh_app SET app_id=?", app);
        var deleted = request("DELETE", appPath, owner, null);
        assertEquals(204, deleted.statusCode(), deleted.body());
        for (String table : List.of("app_grants", "data_bindings", "data_resources", "app_revisions", "app_environments", "schema_plans", "publish_plans", "app_releases"))
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + prefix + table + " WHERE app_id=?", Integer.class, app), table);
        for (UUID revision : revisions)
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + prefix + "app_revision_functions WHERE revision_id=?", Integer.class, revision));
        for (var binding : bindings) {
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + prefix + "schema_versions WHERE binding_id=?", Integer.class, binding.get("id")));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM pg_namespace WHERE nspname=?", Integer.class, binding.get("schema_name")));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname IN (?,?)", Integer.class, binding.get("owner_role"), binding.get("runtime_role")));
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM " + prefix + "app_blobs WHERE tenant_id=?", Integer.class, tenant), "only the other app's shared function remains");
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM pg_namespace WHERE nspname IN (?,?)", Integer.class, DATA_PREFIX + "mfour_other_dev", DATA_PREFIX + "mfour_other_prod"));
        assertEquals(200, request("GET", otherPath, owner, null).statusCode());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM " + prefix + "data_sources WHERE id=?", Integer.class, source));
        assertEquals(404, request("DELETE", appPath, owner, null).statusCode());
        assertNotEquals(200, call("broken", Map.of(), publishedToken).statusCode());
        UUID recreated = id(request("POST", "/v1/tenants/" + tenant + "/apps", owner, "{\"name\":\"New shop\",\"code\":\"shop\"}"));
        String recreatedPath = "/v1/tenants/" + tenant + "/apps/" + recreated;
        assertEquals(200, request("POST", recreatedPath + "/bindings", owner, json.writeValueAsString(Map.of("datasourceId", source, "environment", "dev"))).statusCode());
        assertEquals(204, request("DELETE", recreatedPath, owner, null).statusCode());
    }

    @Test @Order(7) void failedProvisioningDoesNotGiveDeletionOwnershipOfAnExistingRole() throws Exception {
        String owner = owner();
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        UUID source = jdbc.queryForObject("SELECT id FROM \"" + SCHEMA + "\".data_sources WHERE tenant_id=?", UUID.class, tenant);
        UUID blocked = id(request("POST", "/v1/tenants/" + tenant + "/apps", owner, "{\"name\":\"Blocked\",\"code\":\"blocked\"}"));
        String path = "/v1/tenants/" + tenant + "/apps/" + blocked, role = DATA_PREFIX + "mfour_blocked_dev_app";
        assertTrue(role.startsWith(DATA_PREFIX));
        jdbc.execute("CREATE ROLE \"" + role + "\" NOLOGIN");
        try {
            assertEquals(409, request("POST", path + "/bindings", owner, json.writeValueAsString(Map.of("datasourceId", source, "environment", "dev"))).statusCode());
            assertEquals(409, request("DELETE", path, owner, null).statusCode());
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname=?", Integer.class, role));
        } finally { jdbc.execute("DROP ROLE IF EXISTS \"" + role + "\""); }
        assertEquals(204, request("DELETE", path, owner, null).statusCode());
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private void schema(String entities) throws Exception {
        String owner = owner();
        var plan = json.readTree(created(request("POST", appPath + "/envs/dev/schema:plan", owner, entities)).body());
        assertFalse(plan.get("blocked").asBoolean(), plan.toString());
        var applied = request("POST", appPath + "/envs/dev/schema:apply", owner, "{\"planId\":\"" + plan.get("id").asText() + "\",\"confirmDestructive\":true}");
        assertEquals(200, applied.statusCode(), applied.body());
    }
    private void revision(Map<String, String> sources) throws Exception {
        var functions = new TreeMap<String, Object>();
        for (String name : sources.keySet()) functions.put(name, Map.of());
        var manifest = Map.of("code", "shop", "name", "小店", "pages", List.of(Map.of("path", "index.html", "title", "首页")),
                "functions", functions, "entities", Map.of("orders", Map.of("pageRead", true)));
        var response = request("POST", appPath + "/envs/dev/revisions", owner(), json.writeValueAsString(Map.of("manifest", manifest, "functions", sources)));
        assertTrue(response.statusCode() == 201 || response.statusCode() == 200, response.body());
    }
    private static List<String> pages() { return List.of("index.html", "main.js"); }
    private String publishBody(String revision, List<String> pages) throws Exception {
        var files = pages.stream().map(p -> Map.of("path", p, "sha256", SHA + (p.length() % 10), "bytes", 10 + p.length())).toList();
        return json.writeValueAsString(Map.of("revisionId", revision, "pages", files));
    }
    private JsonNode plan(String owner, String revision) throws Exception {
        return json.readTree(created(request("POST", appPath + "/envs/prod/publish:plan", owner, publishBody(revision, pages()))).body());
    }
    private static String confirm(JsonNode plan) { return "{\"planId\":\"" + plan.get("id").asText() + "\",\"confirm\":true}"; }
    private JsonNode apply(String owner, JsonNode plan) throws Exception {
        var response = request("POST", appPath + "/envs/prod/publish:apply", owner, confirm(plan));
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }
    private static List<String> stepNames(JsonNode plan) {
        var result = new ArrayList<String>();
        plan.at("/schema/steps").forEach(s -> result.add(s.get("action").asText() + ":" + s.get("entity").asText() + (s.hasNonNull("field") ? "." + s.get("field").asText() : "")));
        return result;
    }
    private static List<String> names(JsonNode array) { var result = new ArrayList<String>(); array.forEach(n -> result.add(n.asText())); return result; }
    private HttpResponse<String> call(String function, Object input, String token) throws Exception {
        return call(function, input, token, json.writeValueAsString(Map.of("input", input)), app);
    }
    private HttpResponse<String> call(String function, Object input, String token, String body) throws Exception { return call(function, input, token, body, app); }
    private HttpResponse<String> call(String function, Object input, String token, String body, UUID target) throws Exception {
        return request("POST", "/v1/tenants/" + tenant + "/apps/" + target + "/envs/prod/functions/" + function + ":call", token, body);
    }
    private HttpResponse<String> prodQuery(String entity, Object query, String token) throws Exception {
        return request("POST", appPath + "/envs/prod/data/" + entity + ":query", token, json.writeValueAsString(Map.of("query", query)));
    }
    private JsonNode body(HttpResponse<String> response) throws Exception {
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }
    private String owner() throws Exception { return exchange("m4-owner", tenant, null); }
    private String principal(String user) throws Exception {
        return com.nimbusds.jwt.SignedJWT.parse(exchange(user, null, null)).getJWTClaimsSet().getSubject();
    }
    private String service(UUID target) throws Exception { return token(KEYS.service(tenant, target)); }
    private String exchange(String user, UUID tenant, UUID app) throws Exception { return token(KEYS.exchange(user, tenant, app)); }
    private String token(Map<String, String> fields) throws Exception {
        String body = String.join("&", fields.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).toList());
        var response = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/oauth/token")).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body()).get("access_token").asText();
    }
    private HttpResponse<String> request(String method, String path, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(90));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> created(HttpResponse<String> response) {
        assertEquals(201, response.statusCode(), response.body()); return response;
    }
    private UUID id(HttpResponse<String> response) throws Exception {
        assertTrue(response.statusCode() < 300, response.body());
        return UUID.fromString(json.readTree(response.body()).get("id").asText());
    }
    private static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
