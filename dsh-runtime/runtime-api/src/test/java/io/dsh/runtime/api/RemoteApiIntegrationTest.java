package io.dsh.runtime.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.SignedJWT;
import io.dsh.runtime.control.ControlService;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.mockito.Mockito.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "DSH_REMOTE_PG_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RemoteApiIntegrationTest {
    private static final String SCHEMA = "dsh_rt_test_api_" + UUID.randomUUID().toString().replace("-", "");
    private static final String DATA_PREFIX = "dsh_rt_test_" + UUID.randomUUID().toString().replace("-", "").substring(0,8) + "_";
    private static final TestKeys KEYS = new TestKeys();
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    @LocalServerPort int port;
    @Autowired DataSource dataSource;
    @Autowired io.dsh.runtime.persistence.ConnectionPools businessPools;
    @MockitoSpyBean ControlService control;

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
        registry.add("runtime.auth.issuer", () -> "https://runtime.test");
        registry.add("runtime.auth.audience", () -> "lowcode-management-api");
        registry.add("runtime.auth.token-endpoint-audience", () -> TestKeys.TOKEN_ENDPOINT);
        registry.add("runtime.auth.subject-audience", () -> TestKeys.SUBJECT_AUDIENCE);
        registry.add("runtime.auth.signing-private-key-path", () -> KEYS.path("platform-private.pem"));
        registry.add("runtime.auth.signing-public-key-path", () -> KEYS.path("platform-public.pem"));
        registry.add("runtime.auth.signing-key-id", () -> "test-key");
        registry.add("runtime.auth.access-token-ttl-seconds", () -> 120);
        registry.add("runtime.auth.clients.dsh-test.public-key-path", () -> KEYS.path("client-public.pem"));
        registry.add("runtime.auth.clients.dsh-test.subject-issuer", () -> "dsh");
        registry.add("runtime.auth.clients.dsh-test.allowed-scopes", () -> String.join(",", TestKeys.SCOPES));
        registry.add("runtime.auth.subject-issuers.dsh.issuer", () -> TestKeys.SUBJECT_ISSUER);
        registry.add("runtime.auth.subject-issuers.dsh.public-key-path", () -> KEYS.path("subject-public.pem"));
    }
    @AfterAll void cleanOwnSchema() throws Exception {
        assertTrue(SCHEMA.matches("dsh_rt_test_api_[a-f0-9]{32}"));
        businessPools.close();
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        var managed = jdbc.queryForList("SELECT schema_name FROM \"" + SCHEMA + "\".data_bindings", String.class);
        var roles = new java.util.ArrayList<>(jdbc.queryForList("SELECT runtime_role FROM \"" + SCHEMA + "\".data_bindings", String.class));
        roles.addAll(jdbc.queryForList("SELECT owner_role FROM \"" + SCHEMA + "\".data_bindings", String.class));
        for (String name : managed) { assertTrue(name.startsWith(DATA_PREFIX)); jdbc.execute("DROP SCHEMA IF EXISTS \""+name+"\" CASCADE"); }
        for (String name : roles) { assertTrue(name.startsWith(DATA_PREFIX)); jdbc.execute("DROP ROLE IF EXISTS \""+name+"\""); }
        // The shared login role of this test's runtime (M5), created with the first binding.
        jdbc.execute("DROP ROLE IF EXISTS \""+DATA_PREFIX+"exec\"");
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS \"" + SCHEMA + "\" CASCADE");
        } finally { KEYS.clean(); }
    }
    @Test void authenticationTenantIsolationScopedGrantsAndImmediateRevocation() throws Exception {
        assertEquals(401, request("GET", "/v1/me/tenants", null, null).statusCode());
        assertEquals(401, request("POST", "/eval", null, "{}").statusCode());
        String aliceGlobal = exchange("alice", null, null);
        String bobGlobal = exchange("bob", null, null);
        UUID bob = UUID.fromString(SignedJWT.parse(bobGlobal).getJWTClaimsSet().getSubject());
        assertEquals(400, request("POST", "/v1/tenants", aliceGlobal, "{\"name\":\"Tenant A\"}").statusCode(), "tenant code is required");
        assertEquals(400, request("POST", "/v1/tenants", aliceGlobal, "{\"name\":\"Tenant A\",\"code\":\"Tenant-A\"}").statusCode());
        var createdA = request("POST", "/v1/tenants", aliceGlobal, "{\"name\":\"Tenant A\",\"code\":\"tenanta\"}");
        assertEquals(201, createdA.statusCode(), createdA.body());
        assertEquals("tenanta", json.readTree(createdA.body()).get("code").asText());
        UUID tenantA = id(createdA);
        assertEquals(409, request("POST", "/v1/tenants", bobGlobal, "{\"name\":\"Copy\",\"code\":\"tenanta\"}").statusCode(), "tenant codes are global");
        var createdB = request("POST", "/v1/tenants", bobGlobal, "{\"name\":\"Tenant B\",\"code\":\"tenantb\"}");
        assertEquals(201, createdB.statusCode(), createdB.body());
        UUID tenantB = id(createdB);
        String alice = exchange("alice", tenantA, null);
        String bobTenantB = exchange("bob", tenantB, null);
        assertEquals(400, request("POST", "/v1/tenants/" + tenantA + "/apps", alice, "{\"name\":\"Orders\"}").statusCode(), "app code is required");
        var appResponse = request("POST", "/v1/tenants/" + tenantA + "/apps", alice, "{\"name\":\"Orders\",\"code\":\"orders\"}");
        assertEquals(201, appResponse.statusCode(), appResponse.body());
        assertEquals("orders", json.readTree(appResponse.body()).get("code").asText());
        assertEquals(409, request("POST", "/v1/tenants/" + tenantA + "/apps", alice, "{\"name\":\"Copy\",\"code\":\"orders\"}").statusCode());
        UUID app = id(appResponse);
        String appPath = "/v1/tenants/" + tenantA + "/apps/" + app;
        assertEquals(200, request("GET", appPath, alice, null).statusCode());
        var unauthorized = request("GET", appPath, bobTenantB, null);
        var nonexistent = request("GET", "/v1/tenants/" + tenantA + "/apps/" + UUID.randomUUID(), bobTenantB, null);
        assertEquals(403, unauthorized.statusCode(), unauthorized.body());
        assertEquals(unauthorized.body(), nonexistent.body());
        assertEquals(400, exchangeResponse(KEYS.exchange("bob", tenantA, null)).statusCode());
        assertEquals(201, request("POST", "/v1/tenants/" + tenantA + "/members", alice,
                "{\"principalId\":\"" + bob + "\",\"role\":\"MEMBER\"}").statusCode());
        String bobMember = exchange("bob", tenantA, null);
        var hiddenApp = request("GET", appPath, bobMember, null);
        var missingApp = request("GET", "/v1/tenants/" + tenantA + "/apps/" + UUID.randomUUID(), bobMember, null);
        assertEquals(404, hiddenApp.statusCode());
        assertEquals(hiddenApp.body(), missingApp.body());
        assertEquals(204, request("PUT", appPath + "/grants/" + bob, alice, "{\"role\":\"VIEWER\"}").statusCode());
        String bobApp = exchange("bob", tenantA, app);
        assertEquals(200, request("GET", appPath, bobApp, null).statusCode());
        assertEquals(403, request("GET", "/v1/tenants/" + tenantA + "/members", bobApp, null).statusCode());
        var escalation = KEYS.exchange("bob", tenantA, app); escalation.put("scope", "member:write");
        assertEquals(400, exchangeResponse(escalation).statusCode());
        assertEquals(204, request("DELETE", appPath + "/grants/" + bob, alice, null).statusCode());
        assertEquals(401, request("GET", appPath, bobApp, null).statusCode());
        assertEquals(204, request("PUT", appPath + "/grants/" + bob, alice, "{\"role\":\"VIEWER\"}").statusCode());
        String restored = exchange("bob", tenantA, app);
        assertEquals(204, request("PATCH", "/v1/tenants/" + tenantA + "/members/" + bob, alice, "{\"active\":false}").statusCode());
        assertEquals(401, request("GET", appPath, restored, null).statusCode());
        var replay = KEYS.exchange("alice", null, null);
        assertEquals(200, exchangeResponse(replay).statusCode());
        var replayed = exchangeResponse(replay);
        assertEquals(401, replayed.statusCode());
        assertEquals("invalid_client", json.readTree(replayed.body()).get("error").asText());
    }
    @Test void malformedAndUnauthenticatedTokenRequestsDoNotLeakDetails() throws Exception {
        var response = exchangeResponse(Map.of("grant_type", "password"));
        assertEquals(400, response.statusCode());
        assertFalse(response.body().contains("Exception"));
        assertEquals("no-store", response.headers().firstValue("cache-control").orElse(""));
        var wrongService = KEYS.exchange("alice", null, null); wrongService.put("client_id", "unknown");
        assertEquals(401, exchangeResponse(wrongService).statusCode());
    }
    @Test void dependencyFailureReturns503WithoutDatabaseDetails() throws Exception {
        String token = exchange("database-outage-user", null, null);
        UUID principal = UUID.fromString(SignedJWT.parse(token).getJWTClaimsSet().getSubject());
        doThrow(new DataAccessResourceFailureException("secret database connection detail")).when(control).resolveAccess(principal, null, null);
        try {
            var response = request("GET", "/v1/me/tenants", token, null);
            assertEquals(503, response.statusCode());
            assertFalse(response.body().contains("secret"));
            assertFalse(response.body().contains("database"));
            assertEquals("SERVICE_UNAVAILABLE", json.readTree(response.body()).get("code").asText());
        } finally { doCallRealMethod().when(control).resolveAccess(principal, null, null); }
    }
    @Test void p2HttpProvisioningCrudFieldPoliciesAndRevocation() throws Exception {
        String global = exchange("p2-owner", null, null);
        UUID tenant = id(request("POST", "/v1/tenants", global, "{\"name\":\"P2 HTTP\",\"code\":\"p2http\"}"));
        String owner = exchange("p2-owner", tenant, null);
        String base = "/v1/tenants/" + tenant;
        UUID app = id(request("POST", base + "/apps", owner, "{\"name\":\"Orders\",\"code\":\"orders\"}"));
        var registration = new java.util.HashMap<String,Object>();
        registration.put("name", "authorized remote"); registration.put("host", "192.168.0.223");
        registration.put("port", 5432); registration.put("database", "gooci_dsh_apps");
        registration.put("username", env("DB_MASTER_USERNAME", "postgres")); registration.put("password", System.getenv("DB_MASTER_PASSWORD"));
        registration.put("sslMode", "disable");
        var source = request("POST", base + "/datasources", owner, json.writeValueAsString(registration));
        assertEquals(201, source.statusCode(), source.body());
        assertFalse(source.body().contains("password")); assertFalse(source.body().contains("ciphertext"));
        UUID sourceId = id(source);
        assertEquals(200, request("POST", base + "/datasources/" + sourceId + "/test", owner, null).statusCode());
        var binding = request("POST", base + "/apps/" + app + "/bindings", owner,
                json.writeValueAsString(Map.of("datasourceId", sourceId, "environment", "dev")));
        assertEquals(200, binding.statusCode(), binding.body());
        assertEquals(DATA_PREFIX + "p2http_orders_dev", json.readTree(binding.body()).get("schema").asText());
        String bound = base + "/apps/" + app + "/bindings/" + id(binding);
        var resource = request("POST", bound + "/resources", owner, """
                {"name":"orders","fields":[
                  {"name":"name","type":"TEXT","required":true},
                  {"name":"secret","type":"TEXT","readable":false,"writable":true}]}
                """);
        assertEquals(201, resource.statusCode(), resource.body());
        String entity = bound + "/data/orders";
        assertEquals(413, request("POST",entity,owner,json.writeValueAsString(Map.of("name","x".repeat(140000)))).statusCode());
        var inserted = request("POST", entity, owner, "{\"name\":\"Order one\",\"secret\":\"hidden-value\"}");
        assertEquals(201, inserted.statusCode(), inserted.body());
        assertFalse(inserted.body().contains("hidden-value")); assertFalse(inserted.body().contains("secret"));
        UUID rowId = id(inserted);
        assertEquals(200, request("GET", entity + "/" + rowId, owner, null).statusCode());
        assertEquals(403, request("POST", entity + "/query", owner, "{\"fields\":[\"secret\"]}").statusCode());
        assertEquals(400, request("PATCH", entity, owner, "{\"values\":{\"name\":\"all\"}}").statusCode());
        assertEquals(200, request("PATCH", entity, owner, json.writeValueAsString(Map.of("values",Map.of("name","updated"),
                "where",java.util.List.of(Map.of("field","id","op","EQ","value",rowId))))).statusCode());
        String bobGlobal = exchange("p2-viewer",null,null);
        UUID bob = UUID.fromString(SignedJWT.parse(bobGlobal).getJWTClaimsSet().getSubject());
        assertEquals(201, request("POST", base + "/members", owner, json.writeValueAsString(Map.of("principalId",bob,"role","MEMBER"))).statusCode());
        String grant = base + "/apps/" + app + "/grants/" + bob;
        assertEquals(204, request("PUT",grant,owner,"{\"role\":\"VIEWER\"}").statusCode());
        String viewer = exchange("p2-viewer",tenant,app);
        var viewed = json.readTree(request("POST",entity+"/query",viewer,"{}").body());
        assertEquals(1, viewed.size(), "rows belong to the application, not to a platform user");
        assertEquals("updated", viewed.get(0).get("name").asText());
        assertEquals(200,request("GET",entity+"/"+rowId,viewer,null).statusCode());
        assertEquals(403,request("POST",entity,viewer,"{\"name\":\"forbidden\"}").statusCode());
        assertEquals(403,request("GET",base+"/datasources",viewer,null).statusCode());
        assertEquals(204,request("DELETE",grant,owner,null).statusCode());
        assertEquals(401,request("POST",entity+"/query",viewer,"{}").statusCode());
        assertEquals(200,request("PATCH",base+"/datasources/"+sourceId,owner,"{\"active\":false}").statusCode());
        assertEquals(403,request("POST",entity+"/query",owner,"{}").statusCode());
        assertEquals(200,request("PATCH",base+"/datasources/"+sourceId,owner,"{\"active\":true}").statusCode());
        assertEquals(200,request("POST",entity+"/delete",owner,json.writeValueAsString(Map.of("where",
                java.util.List.of(Map.of("field","id","op","EQ","value",rowId))))).statusCode());
        assertEquals(404,request("GET",entity+"/"+rowId,owner,null).statusCode());
    }

    private String exchange(String user, UUID tenant, UUID app) throws Exception {
        var response = exchangeResponse(KEYS.exchange(user, tenant, app));
        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = json.readTree(response.body()); return body.get("access_token").asText();
    }
    private HttpResponse<String> exchangeResponse(Map<String,String> fields) throws Exception {
        String body = String.join("&", fields.entrySet().stream().map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue())).toList());
        return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/oauth/token"))
                .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> request(String method, String path, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(20));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
    private UUID id(HttpResponse<String> response) throws Exception { return UUID.fromString(json.readTree(response.body()).get("id").asText()); }
    private static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
}
