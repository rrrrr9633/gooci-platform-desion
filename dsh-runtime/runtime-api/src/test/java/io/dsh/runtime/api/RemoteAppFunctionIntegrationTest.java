package io.dsh.runtime.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.ArrayList;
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
 * M1 loop over HTTP against the authorized remote PostgreSQL: tables, revision and function runs in real Worker JVMs
 * (dry run, commit, business failure, permissions and diagnostics). Functions have no platform end user.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "DSH_REMOTE_PG_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RemoteAppFunctionIntegrationTest {
    private static final String SCHEMA = "dsh_rt_test_m1_" + UUID.randomUUID().toString().replace("-", "");
    private static final String DATA_PREFIX = "dsh_rt_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + "_";
    private static final TestKeys KEYS = new TestKeys();
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    @LocalServerPort int port;
    @Autowired DataSource dataSource;
    @Autowired io.dsh.runtime.persistence.ConnectionPools businessPools;
    @Autowired io.dsh.runtime.persistence.CapacityGate gate;
    UUID tenant, app, source;
    String appPath, bound;

    static final Map<String, String> SOURCES = Map.ofEntries(
            Map.entry("seedInventory", "export default (ctx, input) => ctx.db.insert('inventory', {sku: input.sku, available: input.available});"),
            Map.entry("createOrder", """
                    export default function (ctx, input) {
                      const ok = ctx.db.decrementIfEnough('inventory', [{field: 'sku', op: 'EQ', value: input.sku}], 'available', input.quantity);
                      if (ok !== 1) ctx.fail('INSUFFICIENT_STOCK', '库存不足');
                      const order = ctx.db.insert('orders', {sku: input.sku, quantity: input.quantity});
                      ctx.log({created: order.id});
                      return {orderId: order.id};
                    }
                    """),
            Map.entry("whoAmI", "export default (ctx) => ({user: typeof ctx.user});"),
            Map.entry("badField", """
                    export default function (ctx, input) {
                      ctx.log('before insert');
                      return ctx.db.insert('orders', {sku: input.sku, qty: 1});
                    }
                    """),
            Map.entry("missingRequired", "export default function (ctx) {\n  return ctx.db.insert('orders', {sku: 'x'});\n}\n"),
            Map.entry("swallowed", """
                    export default function (ctx) {
                      try { ctx.db.insert('orders', {sku: 'x'}); } catch (e) { ctx.log(e.message); }
                      return {ok: true};
                    }
                    """),
            Map.entry("scriptError", "export default function (ctx, input) {\n  const customer = input.customer;\n  return customer.name;\n}\n"),
            Map.entry("forever", "export default () => { while (true) {} };"),
            // Holds its slot until the transaction's operation budget runs out: data calls keep the statement count low.
            Map.entry("busyReads", "export default (ctx) => { for (;;) ctx.db.count('orders'); };"),
            Map.entry("insertThenSpin", "export default (ctx, input) => { ctx.db.insert('orders', {sku: input.sku, quantity: 1}); while (true) {} };"),
            Map.entry("ping", "export default () => 1;"));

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

    @BeforeAll void provisionAppWithTablesAndRevision() throws Exception {
        tenant = id(request("POST", "/v1/tenants", exchange("m1-owner", null, null), "{\"name\":\"M1\",\"code\":\"mone\"}"));
        String owner = owner();
        app = id(request("POST", "/v1/tenants/" + tenant + "/apps", owner, "{\"name\":\"Orders\",\"code\":\"orders\"}"));
        appPath = "/v1/tenants/" + tenant + "/apps/" + app;
        var registration = new HashMap<String, Object>();
        registration.put("name", "authorized remote"); registration.put("host", "192.168.0.223"); registration.put("port", 5432);
        registration.put("database", "gooci_dsh_apps"); registration.put("username", env("DB_MASTER_USERNAME", "postgres"));
        registration.put("password", System.getenv("DB_MASTER_PASSWORD")); registration.put("sslMode", "disable");
        source = id(request("POST", "/v1/tenants/" + tenant + "/datasources", owner, json.writeValueAsString(registration)));
        var binding = request("POST", appPath + "/bindings", owner, json.writeValueAsString(Map.of("datasourceId", source, "environment", "dev")));
        assertEquals(200, binding.statusCode(), binding.body());
        bound = appPath + "/bindings/" + id(binding);
        created(request("POST", bound + "/resources", owner, """
                {"name":"inventory","fields":[
                  {"name":"sku","type":"TEXT","required":true,"unique":true},{"name":"available","type":"INTEGER","required":true}]}"""));
        created(request("POST", bound + "/resources", owner, """
                {"name":"orders","fields":[
                  {"name":"sku","type":"TEXT","required":true},{"name":"quantity","type":"INTEGER","required":true},{"name":"note","type":"TEXT"}]}"""));
        var revision = request("POST", appPath + "/envs/dev/revisions", owner, revisionBody(manifest(), SOURCES));
        assertEquals(201, revision.statusCode(), revision.body());
    }

    @AfterAll void cleanOwnSchema() throws Exception {
        assertTrue(SCHEMA.matches("dsh_rt_test_m1_[a-f0-9]{32}"));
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

    @Test void revisionsAreValidatedStrictlyAndIdenticalSnapshotsAreReused() throws Exception {
        String owner = owner();
        var unknown = request("POST", appPath + "/envs/dev/revisions", owner,
                "{\"manifest\":{\"code\":\"orders\",\"name\":\"订单\",\"rolez\":[]},\"functions\":{}}");
        assertEquals(400, unknown.statusCode());
        assertEquals("manifest.rolez", json.readTree(unknown.body()).at("/details/path").asText(), unknown.body());
        var roles = request("POST", appPath + "/envs/dev/revisions", owner,
                "{\"manifest\":{\"code\":\"orders\",\"name\":\"订单\",\"roles\":[]},\"functions\":{}}");
        assertEquals("manifest.roles", json.readTree(roles.body()).at("/details/path").asText(), "app.json declares no platform roles");
        var otherCode = request("POST", appPath + "/envs/dev/revisions", owner, "{\"manifest\":{\"code\":\"billing\",\"name\":\"x\"},\"functions\":{}}");
        assertEquals(400, otherCode.statusCode(), otherCode.body());
        assertEquals("manifest.code", json.readTree(otherCode.body()).at("/details/path").asText(), otherCode.body());
        var mismatch = request("POST", appPath + "/envs/dev/revisions", owner, revisionBody(manifest(), Map.of("ping", "export default () => 1;")));
        assertEquals(400, mismatch.statusCode());
        assertTrue(json.readTree(mismatch.body()).get("message").asText().contains("createOrder"), mismatch.body());
        var again = request("POST", appPath + "/envs/dev/revisions", owner, revisionBody(manifest(), SOURCES));
        assertEquals(200, again.statusCode(), again.body());
        assertTrue(json.readTree(again.body()).get("reused").asBoolean());
        var current = json.readTree(request("GET", appPath + "/envs/dev/revision", owner, null).body());
        assertEquals(json.readTree(again.body()).get("id").asText(), current.get("id").asText());
        assertEquals(SOURCES.size(), current.get("functions").size());
        assertEquals(404, request("GET", appPath + "/envs/prod/revision", owner, null).statusCode());
    }

    @Test void functionsRunWithoutAPlatformEndUser() throws Exception {
        assertEquals("undefined", run("whoAmI", Map.of(), null).at("/result/user").asText());
        var actAs = request("POST", appPath + "/envs/dev/functions/whoAmI:run", owner(), "{\"actAs\":\"" + UUID.randomUUID() + "\"}");
        assertEquals(400, actAs.statusCode(), actAs.body());
        assertEquals("actAs", json.readTree(actAs.body()).at("/details/path").asText(), actAs.body());
        assertEquals(404, request("GET", appPath + "/envs/dev/test-users", owner(), null).statusCode());
    }

    @Test void dryRunRollsBackCommitPersistsAndBusinessFailuresAreReported() throws Exception {
        String sku = "SKU-" + UUID.randomUUID();
        assertEquals("SUCCEEDED", run("seedInventory", Map.of("sku", sku, "available", 5), false).get("status").asText());
        var dry = run("createOrder", Map.of("sku", sku, "quantity", 2), null);
        assertEquals("SUCCEEDED", dry.get("status").asText(), dry.toString());
        assertTrue(dry.get("dryRun").asBoolean());
        assertEquals(List.of("db.decrementIfEnough", "db.insert"), ops(dry));
        assertEquals(1, dry.at("/trace/0/affected").asInt());
        assertEquals(1, dry.get("logs").size());
        assertEquals(5, available(sku), "dry run must not change data");
        assertEquals(0, orders(sku));
        var committed = run("createOrder", Map.of("sku", sku, "quantity", 2), false);
        assertEquals("SUCCEEDED", committed.get("status").asText(), committed.toString());
        assertFalse(committed.get("dryRun").asBoolean());
        assertEquals(3, available(sku));
        assertEquals(1, orders(sku));
        var insufficient = run("createOrder", Map.of("sku", sku, "quantity", 9), false);
        assertEquals("FAILED", insufficient.get("status").asText());
        assertEquals("BUSINESS", insufficient.at("/error/category").asText());
        assertEquals("INSUFFICIENT_STOCK", insufficient.at("/error/code").asText());
        assertEquals("库存不足", insufficient.at("/error/message").asText());
        assertEquals("functions/createOrder.mjs", insufficient.at("/error/location/file").asText());
        assertEquals(3, insufficient.at("/error/location/line").asInt());
        assertEquals(3, available(sku), "business failure rolls back");
        var duplicate = run("seedInventory", Map.of("sku", sku, "available", 1), false);
        assertEquals("DATA", duplicate.at("/error/category").asText());
        assertEquals("CONFLICT", duplicate.at("/error/code").asText());
        assertEquals("sku", duplicate.at("/error/field").asText(), duplicate.toString());
        assertEquals("unique", duplicate.at("/error/rule").asText());
    }

    @Test void developerPermissionsAreEnforced() throws Exception {
        assertEquals(404, runResponse("noSuchFunction", Map.of(), null, owner()).statusCode());
        String viewerGlobal = exchange("m1-viewer", null, null);
        UUID viewer = UUID.fromString(SignedJWT.parse(viewerGlobal).getJWTClaimsSet().getSubject());
        String owner = owner();
        assertEquals(201, request("POST", "/v1/tenants/" + tenant + "/members", owner, json.writeValueAsString(Map.of("principalId", viewer, "role", "MEMBER"))).statusCode());
        assertEquals(204, request("PUT", appPath + "/grants/" + viewer, owner, "{\"role\":\"VIEWER\"}").statusCode());
        String viewerToken = exchange("m1-viewer", tenant, app);
        assertEquals(200, request("GET", appPath + "/envs/dev/revision", viewerToken, null).statusCode());
        assertEquals(403, runResponse("ping", Map.of(), null, viewerToken).statusCode());
        assertEquals(403, request("POST", appPath + "/envs/dev/revisions", viewerToken, revisionBody(manifest(), SOURCES)).statusCode());
    }

    @Test void diagnosticsNameEntityFieldRuleAndLocation() throws Exception {
        var unknown = run("badField", Map.of("sku", "d1"), null);
        assertEquals("DATA", unknown.at("/error/category").asText(), unknown.toString());
        assertEquals("db.insert", unknown.at("/error/operation").asText());
        assertEquals("orders", unknown.at("/error/entity").asText());
        assertEquals("qty", unknown.at("/error/field").asText());
        assertEquals("unknown_field", unknown.at("/error/rule").asText());
        assertEquals(3, unknown.at("/error/location/line").asInt());
        assertEquals(1, unknown.get("logs").size(), "logs survive failures");
        var required = run("missingRequired", Map.of(), null);
        assertEquals("quantity", required.at("/error/field").asText());
        assertEquals("required", required.at("/error/rule").asText());
        var swallowed = run("swallowed", Map.of(), null);
        assertEquals("FAILED", swallowed.get("status").asText(), "a caught data failure still cannot commit");
        assertEquals("quantity", swallowed.at("/error/field").asText());
        assertEquals(2, swallowed.at("/error/location/line").asInt());
        var script = run("scriptError", Map.of(), null);
        assertEquals("SCRIPT", script.at("/error/category").asText());
        assertTrue(script.at("/error/message").asText().contains("TypeError"), script.toString());
        assertEquals(3, script.at("/error/location/line").asInt());
        var forever = run("forever", Map.of(), null);
        assertEquals("LIMIT", forever.at("/error/category").asText(), forever.toString());
        for (var node : List.of(unknown, required, script, forever)) {
            String text = node.toString();
            assertFalse(text.contains("password") || text.contains("dsh_rt_") || text.contains("SELECT") || text.contains("Exception"), text);
        }
    }

    @Test void invalidSourceFailsDuringSyncWithoutMovingTheRevision() throws Exception {
        String current = json.readTree(request("GET", appPath + "/envs/dev/revision", owner(), null).body()).path("id").asText();
        for (String invalid : List.of("export default function(ctx){\n return 1 +;\n}", "export default async()=>1;")) {
            var sources = new HashMap<>(SOURCES);
            sources.put("ping", invalid);
            var response = request("POST", appPath + "/envs/dev/revisions", owner(), revisionBody(manifest(), sources));
            assertEquals(400, response.statusCode(), response.body());
            var error = json.readTree(response.body());
            assertEquals("source_validation", error.at("/details/rule").asText());
            assertEquals("functions/ping.mjs", error.at("/details/file").asText());
            assertEquals(current, json.readTree(request("GET", appPath + "/envs/dev/revision", owner(), null).body()).path("id").asText());
        }
        assertEquals("SUCCEEDED", run("ping", Map.of(), null).path("status").asText());
    }

    @Test void concurrentCallsOfOneTenantAreNotCappedPerTenant() throws Exception {
        String owner = owner();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var calls = new ArrayList<java.util.concurrent.Future<HttpResponse<String>>>();
            for (int i = 0; i < 8; i++) calls.add(executor.submit(() -> runResponse("ping", Map.of(), null, owner)));
            for (var call : calls) {
                var response = call.get(60, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(200, response.statusCode(), response.body());
                var body = json.readTree(response.body());
                assertEquals("SUCCEEDED", body.get("status").asText(), body.toString());
                assertTrue(body.at("/timing/queueMs").isNumber());
            }
        }
    }

    @Test void aFullDatabaseConcurrencyQueuesCallsUpToTheWaitThenAnswers429WithRetryAfter() throws Exception {
        String owner = owner();
        runResponse("ping", Map.of(), null, owner);
        var held = new ArrayList<io.dsh.runtime.persistence.CapacityGate.Permit>();
        UUID busy = UUID.randomUUID();
        try {
            for (int i = 0; i < gate.settings().permits(); i++) held.add(gate.enter(busy));
            long started = System.nanoTime();
            var rejected = runResponse("ping", Map.of(), null, owner);
            long waited = (System.nanoTime() - started) / 1_000_000;
            assertEquals(429, rejected.statusCode(), rejected.body());
            assertEquals("1", rejected.headers().firstValue("retry-after").orElse(""));
            assertEquals("queue_timeout", json.readTree(rejected.body()).at("/details/rule").asText());
            assertTrue(waited < 3_000, "waited " + waited + " ms");
            var pages = query("orders", Map.of("limit", 1), null);
            assertEquals(429, pages.statusCode(), "page queries share the same database concurrency");
            // A permit released while a call waits goes to that call.
            try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var waiting = executor.submit(() -> runResponse("ping", Map.of(), null, owner));
                for (int i = 0; i < 200 && gate.snapshot().waiting() == 0; i++) Thread.sleep(5);
                assertEquals(1, gate.snapshot().waiting(), "the call waits in the queue");
                Thread.sleep(100);
                held.remove(0).close();
                var admitted = waiting.get(30, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(200, admitted.statusCode(), admitted.body());
                assertTrue(json.readTree(admitted.body()).at("/timing/queueMs").asLong() >= 100, admitted.body());
            }
        } finally { held.forEach(io.dsh.runtime.persistence.CapacityGate.Permit::close); }
        assertEquals(200, runResponse("ping", Map.of(), null, owner).statusCode());
    }

    @Test void aLongCallDoesNotDisturbConcurrentCallsOnTheSameWorkers() throws Exception {
        String owner = owner();
        assertEquals(200, runResponse("ping", Map.of(), null, owner).statusCode());
        record Done(JsonNode body, long at) {}
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            // About a second in its slot (until the transaction's operation budget), with few statements.
            var busy = executor.submit(() -> new Done(json.readTree(runResponse("busyReads", Map.of(), null, owner).body()), System.nanoTime()));
            Thread.sleep(300);
            var pings = new ArrayList<java.util.concurrent.Future<Done>>();
            for (int i = 0; i < 6; i++)
                pings.add(executor.submit(() -> new Done(json.readTree(runResponse("ping", Map.of(), null, owner).body()), System.nanoTime())));
            var long_ = busy.get(30, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("FAILED", long_.body().get("status").asText(), long_.body().toString());
            assertTrue(long_.body().at("/timing/totalMs").asLong() >= 600, long_.body().toString());
            for (var ping : pings) {
                var done = ping.get(30, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals("SUCCEEDED", done.body().get("status").asText(), done.body().toString());
                assertTrue(done.at() < long_.at(), "the ping finished while the long call still held its slot: " + done.body());
            }
        }
        // Only that invocation failed: no process was replaced.
        var after = run("ping", Map.of(), null);
        assertEquals("SUCCEEDED", after.get("status").asText());
        assertTrue(after.at("/timing/workerCall").asInt() > 1, after.toString());
    }

    @Test void aFailedWorkerLeavesNothingCommittedAndNoTransactionOpen() throws Exception {
        String sku = "SPIN-" + UUID.randomUUID();
        var spun = run("insertThenSpin", Map.of("sku", sku), false);
        assertEquals("LIMIT", spun.at("/error/category").asText(), spun.toString());
        assertEquals("db.insert", spun.at("/trace/0/op").asText(), "the insert ran in the API process before the guest failed");
        var rows = json.readTree(query("orders", Map.of("where", List.of(Map.of("field", "sku", "op", "EQ", "value", sku))), null).body());
        assertEquals(0, rows.get("rows").size(), "the transaction was rolled back");
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        int open = -1;
        for (int i = 0; i < 50 && open != 0; i++) {
            open = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE usename = ? AND state LIKE 'idle in transaction%'",
                    Integer.class, DATA_PREFIX + "exec");
            if (open != 0) Thread.sleep(100);
        }
        assertEquals(0, open, "no business transaction is left open");
    }

    @Test void theWorkerSandboxOfTheseTestsHasNoNetwork() throws Exception {
        Assumptions.assumeTrue(java.nio.file.Files.isExecutable(TestKeys.SANDBOX_EXEC), "macOS sandbox only");
        var probe = List.of("/usr/bin/nc", "-z", "-G", "3", env("DB_MASTER_HOST", "192.168.0.223"), env("DB_MASTER_PORT", "5432"));
        assertEquals(0, new ProcessBuilder(probe).redirectErrorStream(true).start().waitFor(), "the database is reachable outside the sandbox");
        var sandboxed = new ArrayList<>(List.of(TestKeys.SANDBOX_EXEC.toString(), "-p", TestKeys.NO_NETWORK));
        sandboxed.addAll(probe);
        assertNotEquals(0, new ProcessBuilder(sandboxed).redirectErrorStream(true).start().waitFor(),
                "Workers of these tests run where they cannot reach the database or anything else");
    }

    @Test void devDataQueriesPagesAndSeeds() throws Exception {
        String owner = owner(), sku = "DD-" + UUID.randomUUID(), other = "DD-" + UUID.randomUUID();
        var seed = new LinkedHashMap<String, Object>();
        seed.put("inventory", List.of(Map.of("sku", sku, "available", 4)));
        seed.put("orders", List.of(Map.of("sku", sku, "quantity", 1), Map.of("sku", sku, "quantity", 2)));
        var seeded = request("POST", appPath + "/envs/dev/data:seed", owner, json.writeValueAsString(Map.of("seed", seed)));
        assertEquals(201, seeded.statusCode(), seeded.body());
        var inserted = json.readTree(seeded.body());
        assertEquals(1, inserted.at("/inserted/inventory").size());
        assertEquals(2, inserted.at("/inserted/orders").size());
        assertEquals(3, inserted.get("rows").asInt());
        assertEquals(4, available(sku), "seed rows persist");
        assertEquals(2, orders(sku));
        var bySku = Map.of("where", List.of(Map.of("field", "sku", "op", "EQ", "value", sku)), "withTotal", true, "fields", List.of("quantity"),
                "orderBy", List.of(Map.of("field", "quantity")));
        var inspected = query("orders", bySku, null);
        assertEquals(200, inspected.statusCode(), inspected.body());
        var page = json.readTree(inspected.body());
        assertEquals(2, page.get("total").asInt());
        assertEquals(1, page.at("/rows/0/quantity").asInt());
        assertEquals(2, json.readTree(query("orders", bySku, true).body()).get("total").asInt(), "pageRead opens orders to pages");
        var notOpened = query("inventory", Map.of(), true);
        assertEquals(403, notOpened.statusCode(), notOpened.body());
        assertEquals("page_read", json.readTree(notOpened.body()).at("/details/rule").asText());
        assertTrue(json.readTree(notOpened.body()).at("/details/hint").asText().contains("pageRead"), notOpened.body());
        assertEquals(200, query("inventory", Map.of("where", List.of(Map.of("field", "sku", "op", "EQ", "value", sku))), null).statusCode(),
                "developer inspection is not limited to pageRead");
        var typo = request("POST", appPath + "/envs/dev/data/orders:query", owner, json.writeValueAsString(Map.of("query", Map.of("were", List.of()))));
        assertEquals(400, typo.statusCode(), typo.body());
        assertEquals("query.were", json.readTree(typo.body()).at("/details/path").asText());
        var unknownField = query("orders", Map.of("where", List.of(Map.of("field", "qty", "op", "EQ", "value", 1))), null);
        assertEquals(400, unknownField.statusCode(), unknownField.body());
        assertEquals("qty", json.readTree(unknownField.body()).at("/details/field").asText());
        var partial = new LinkedHashMap<String, Object>();
        partial.put("inventory", List.of(Map.of("sku", other, "available", 1)));
        partial.put("orders", List.of(Map.of("sku", other, "quantity", 1), Map.of("sku", other)));
        var failed = request("POST", appPath + "/envs/dev/data:seed", owner, json.writeValueAsString(Map.of("seed", partial)));
        assertEquals(400, failed.statusCode(), failed.body());
        var failure = json.readTree(failed.body());
        assertEquals("seed.orders[1]", failure.at("/details/path").asText(), failed.body());
        assertEquals("quantity", failure.at("/details/field").asText());
        assertEquals(0, json.readTree(request("POST", bound + "/data/inventory/query", owner, json.writeValueAsString(
                Map.of("where", List.of(Map.of("field", "sku", "op", "EQ", "value", other))))).body()).size(), "a failed seed writes nothing");
        var tooMany = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < 51; i++) tooMany.add(Map.of("sku", "x" + i, "quantity", 1));
        assertEquals(400, request("POST", appPath + "/envs/dev/data:seed", owner, json.writeValueAsString(Map.of("seed", Map.of("orders", tooMany)))).statusCode());
        String viewerGlobal = exchange("dd-viewer", null, null);
        UUID viewer = UUID.fromString(SignedJWT.parse(viewerGlobal).getJWTClaimsSet().getSubject());
        assertEquals(201, request("POST", "/v1/tenants/" + tenant + "/members", owner, json.writeValueAsString(Map.of("principalId", viewer, "role", "MEMBER"))).statusCode());
        assertEquals(204, request("PUT", appPath + "/grants/" + viewer, owner, "{\"role\":\"VIEWER\"}").statusCode());
        String viewerToken = exchange("dd-viewer", tenant, app);
        assertEquals(403, request("POST", appPath + "/envs/dev/data/orders:query", viewerToken, "{}").statusCode());
        assertEquals(403, request("POST", appPath + "/envs/dev/data:seed", viewerToken, json.writeValueAsString(Map.of("seed", seed))).statusCode());
    }

    @Test void schemaMigrationsTypesAndSeededRunsOverHttp() throws Exception {
        String owner = owner();
        UUID schemaApp = id(request("POST", "/v1/tenants/" + tenant + "/apps", owner, "{\"name\":\"Schema\",\"code\":\"schema\"}"));
        String base = "/v1/tenants/" + tenant + "/apps/" + schemaApp;
        assertEquals(200, request("POST", base + "/bindings", owner, json.writeValueAsString(Map.of("datasourceId", source, "environment", "dev"))).statusCode());
        var typo = request("POST", base + "/envs/dev/schema:plan", owner,
                "{\"entities\":[{\"name\":\"tags\",\"fields\":[{\"name\":\"label\",\"type\":\"TEXT\",\"requird\":true}]}]}");
        assertEquals(400, typo.statusCode(), typo.body());
        assertEquals("entities[0].fields[0].requird", json.readTree(typo.body()).at("/details/path").asText());
        assertEquals(400, request("POST", base + "/envs/dev/schema:plan", owner, "{\"entities\":[],\"users\":{\"fields\":[]}}").statusCode(),
                "there are no platform user fields");
        assertEquals(409, request("POST", base + "/envs/prod/schema:plan", owner, "{\"entities\":[]}").statusCode());
        var plan = request("POST", base + "/envs/dev/schema:plan", owner, """
                {"entities":[{"name":"tags","label":"标签","fields":[
                   {"name":"label","type":"TEXT","required":true},{"name":"weight","type":"DECIMAL"},
                   {"name":"kind","type":"ENUM","options":[{"value":"a","label":"甲"},{"value":"b"}]}]}]}""");
        assertEquals(201, plan.statusCode(), plan.body());
        var planJson = json.readTree(plan.body());
        var actions = new ArrayList<String>(); planJson.get("steps").forEach(step -> actions.add(step.get("action").asText()));
        assertEquals(List.of("create_entity"), actions);
        assertEquals(planJson.get("id").asText(), json.readTree(request("GET", base + "/envs/dev/schema-plans/" + planJson.get("id").asText(), owner, null).body()).get("id").asText());
        var apply = request("POST", base + "/envs/dev/schema:apply", owner, "{\"planId\":\"" + planJson.get("id").asText() + "\"}");
        assertEquals(200, apply.statusCode(), apply.body());
        assertEquals(1, json.readTree(apply.body()).get("version").asInt());
        var exported = json.readTree(request("GET", base + "/envs/dev/schema", owner, null).body());
        assertEquals("tags", exported.at("/entities/0/name").asText());
        assertEquals(DATA_PREFIX + "mone_schema_dev", exported.get("schema").asText(), "one readable schema per application environment");
        var types = request("GET", base + "/envs/dev/schema/types.d.ts", owner, null);
        assertEquals(200, types.statusCode());
        assertTrue(types.body().contains("export interface Tags extends SystemFields") && types.body().contains("kind: 'a' | 'b' | null;"), types.body());
        var revision = request("POST", base + "/envs/dev/revisions", owner, revisionBody(Map.of("code", "schema", "name", "标签",
                "functions", Map.of("report", Map.of("description", "按类别统计"))),
                Map.of("report", """
                        export default function (ctx) {
                          const page = ctx.db.select('tags', {where: {field: 'kind', op: 'EQ', value: 'a'}, withTotal: true});
                          return {count: page.total, weight: ctx.decimal.mul(page.rows[0] ? page.rows[0].weight : '0', 2)};
                        }
                        """)));
        assertEquals(201, revision.statusCode(), revision.body());
        var seeded = request("POST", base + "/envs/dev/functions/report:run", owner, json.writeValueAsString(Map.of(
                "seed", Map.of("tags", List.of(Map.of("label", "x", "weight", "1.5", "kind", "a"), Map.of("label", "y", "kind", "b"))))));
        var result = json.readTree(seeded.body());
        assertEquals("SUCCEEDED", result.get("status").asText(), seeded.body());
        assertEquals(1, result.at("/result/count").asInt());
        assertEquals("3", result.at("/result/weight").asText());
        assertEquals("seed.insert", result.at("/trace/0/op").asText());
        assertEquals(0, json.readTree(request("POST", base + "/envs/dev/functions/report:run", owner, "{}").body()).at("/result/count").asInt(), "seed rolled back");
        assertEquals(400, request("POST", base + "/envs/dev/functions/report:run", owner, json.writeValueAsString(Map.of("dryRun", false,
                "seed", Map.of("tags", List.of(Map.of("label", "z")))))).statusCode());
        var badSeed = json.readTree(request("POST", base + "/envs/dev/functions/report:run", owner, json.writeValueAsString(Map.of(
                "seed", Map.of("tags", List.of(Map.of("kind", "a")))))).body());
        assertEquals("seed.insert", badSeed.at("/error/operation").asText());
        assertEquals("label", badSeed.at("/error/field").asText());
        String typesAgain = request("GET", base + "/envs/dev/schema/types.d.ts", owner, null).body();
        assertEquals(types.body(), typesAgain);
    }

    @Test void measuresSequentialOneShotWorkerLatency() throws Exception {
        var totals = new ArrayList<Long>(); var handles = new ArrayList<Long>(); var executes = new ArrayList<Long>(); var starts = new ArrayList<String>();
        for (int i = 0; i < 8; i++) {
            var result = run("ping", Map.of(), null);
            assertEquals("SUCCEEDED", result.get("status").asText(), result.toString());
            totals.add(result.at("/timing/totalMs").asLong());
            handles.add(result.at("/timing/handleMs").asLong());
            starts.add(result.at("/timing/workerStart").asText());
            executes.add(result.at("/timing/executeMs").asLong());
        }
        System.out.println("[M1-LATENCY] runs=8 totalMs p50=" + percentile(totals, 50) + " p95=" + percentile(totals, 95)
                + " handleMs p50=" + percentile(handles, 50) + " executeMs p50=" + percentile(executes, 50) + " all=" + totals + " starts=" + starts);
    }

    private static long percentile(List<Long> values, int p) {
        var sorted = values.stream().sorted().toList();
        return sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(p / 100.0 * sorted.size()) - 1));
    }
    private List<String> ops(JsonNode run) {
        var result = new ArrayList<String>(); run.get("trace").forEach(t -> result.add(t.get("op").asText())); return result;
    }
    private int available(String sku) throws Exception {
        var rows = json.readTree(request("POST", bound + "/data/inventory/query", owner(), json.writeValueAsString(
                Map.of("where", List.of(Map.of("field", "sku", "op", "EQ", "value", sku))))).body());
        return rows.get(0).get("available").asInt();
    }
    private int orders(String sku) throws Exception {
        return json.readTree(request("POST", bound + "/data/orders/query", owner(), json.writeValueAsString(
                Map.of("where", List.of(Map.of("field", "sku", "op", "EQ", "value", sku))))).body()).size();
    }
    private HttpResponse<String> query(String entity, Object query, Boolean page) throws Exception {
        var body = new HashMap<String, Object>(); body.put("query", query);
        if (page != null) body.put("page", page);
        return request("POST", appPath + "/envs/dev/data/" + entity + ":query", owner(), json.writeValueAsString(body));
    }
    private JsonNode run(String function, Object input, Boolean dryRun) throws Exception {
        var response = runResponse(function, input, dryRun, owner());
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }
    private HttpResponse<String> runResponse(String function, Object input, Boolean dryRun, String token) throws Exception {
        var body = new HashMap<String, Object>(); body.put("input", input);
        if (dryRun != null) body.put("dryRun", dryRun);
        return request("POST", appPath + "/envs/dev/functions/" + function + ":run", token, json.writeValueAsString(body));
    }
    private Map<String, Object> manifest() {
        var functions = new TreeMap<String, Object>();
        for (String name : SOURCES.keySet()) functions.put(name, Map.of());
        functions.put("createOrder", Map.of("description", "扣减库存并下单"));
        return Map.of("code", "orders", "name", "订单管理",
                "pages", List.of(Map.of("path", "index.html", "title", "订单列表")),
                "functions", functions, "entities", Map.of("orders", Map.of("pageRead", true)));
    }
    private String revisionBody(Map<String, Object> manifest, Map<String, String> sources) throws Exception {
        return json.writeValueAsString(Map.of("manifest", manifest, "functions", sources));
    }
    private String owner() throws Exception { return exchange("m1-owner", tenant, null); }
    private String exchange(String user, UUID tenant, UUID app) throws Exception {
        var fields = KEYS.exchange(user, tenant, app);
        String body = String.join("&", fields.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue())).toList());
        var response = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/oauth/token")).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body()).get("access_token").asText();
    }
    private HttpResponse<String> request(String method, String path, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(60));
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
