package com.gooci.console.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gooci.console.common.BusinessException;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.web.InternalModelController;
import com.gooci.console.web.OpsModelController;
import com.sun.net.httpserver.HttpServer;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.lang.reflect.Proxy;
import java.net.*;
import java.net.http.HttpRequest;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Run only via check-managed-models.sh. No component scan, app properties or real upstream. */
public final class ManagedModelsCheck {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String DA = "aaaaaaaa-aaaa-4aaa-aaaa-aaaaaaaaaaaa", DB = "bbbbbbbb-bbbb-4bbb-bbbb-bbbbbbbbbbbb";
    static final String OFF = "deepseek-official/deepseek-v4-flash", GPT = "custom/gpt-6.3-astra", GROK = "custom/grok-4.7";
    static final String A = random(), B = random(), INITIAL = random(), FIRST = random(), NEXT = random();
    static final AtomicInteger hits = new AtomicInteger();
    static volatile String expectedKey, expectedRoute;
    static int upstreamPort;
    static volatile boolean browserMode;
    static final String TEST_OPS = random(), CUSTOM = random(), OFFICIAL = random();
    static final AtomicInteger invalidRequests = new AtomicInteger();

    static String random() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
    static String hash(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
    }
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    static void reject(Runnable action) {
        try { action.run(); } catch (BusinessException expected) { return; }
        throw new AssertionError("Expected OPS rejection");
    }

    @EnableWebMvc @EnableTransactionManagement(proxyTargetClass=true)
    public static class Fixture {
        @Bean TomcatServletWebServerFactory server() throws Exception {
            var server = new TomcatServletWebServerFactory(0);
            server.setAddress(InetAddress.getByName("127.0.0.1"));
            return server;
        }
        @Bean ServletRegistrationBean<DispatcherServlet> dispatcher(org.springframework.web.context.WebApplicationContext context) {
            return new ServletRegistrationBean<>(new DispatcherServlet(context), "/");
        }
        // Only this standalone test context accepts a per-run synthetic OPS identity.
        @Bean org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter> opsFixture() {
            var filter = new org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter>();
            filter.addUrlPatterns("/api/ops/*");
            filter.setFilter((req, res, chain) -> {
                var http = (jakarta.servlet.http.HttpServletRequest) req;
                if (!browserMode || !TEST_OPS.equals(http.getHeader("X-Test-Ops"))) {
                    ((jakarta.servlet.http.HttpServletResponse) res).setStatus(403);
                    return;
                }
                try {
                    LoginUserHolder.setScope("ops");
                    LoginUserHolder.setUserId("test-ops");
                    chain.doFilter(req, res);
                } finally { LoginUserHolder.clear(); }
            });
            return filter;
        }
        @Bean DataSourceTransactionManager tx(JdbcTemplate db) {
            return new DataSourceTransactionManager(Objects.requireNonNull(db.getDataSource()));
        }
        @Bean AiProviderVault vault(JdbcTemplate db) { return new AiProviderVault(db, random()); }
        @Bean AiAddresses addresses(JdbcTemplate db, @org.springframework.context.annotation.Lazy CloudLaunchService launches) {
            return new AiAddresses(db, testOps(), launches);
        }
        @Bean CloudLaunchService launches(JdbcTemplate db) throws Exception {
            var registry = new CloudDeploymentRegistry(db, "", "cloud");
            var env = new StandardEnvironment();
            env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            env.getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                    "GOOCI_CLOUD_DEPLOYMENT_CREDENTIAL_HASHES", JSON.writeValueAsString(Map.of(DA,hash(A),DB,hash(B))))));
            return new CloudLaunchService(db, registry, new CloudModuleAccess(db, registry), null, JSON, env);
        }
        @Bean com.gooci.console.web.CloudLaunchController access(CloudLaunchService launches) {
            return new com.gooci.console.web.CloudLaunchController(launches);
        }
        @Bean PlantCatalog plants(CloudLaunchService launches, JdbcTemplate db) {
            return new PlantCatalog(launches, db, "", false);
        }
        @Bean com.gooci.console.web.PlantCatalogController projects(PlantCatalog plants) {
            return new com.gooci.console.web.PlantCatalogController(plants);
        }
        @Bean AiModelService models(JdbcTemplate db, AiProviderVault vault, CloudLaunchService launches) {
            return new AiModelService(db, launches, new ToolAccess(db), vault) {
                @Override public HttpRequest authorize(String deployment, String user, String credential,
                        String enterprise, String provider, ObjectNode body) {
                    var real = super.authorize(deployment, user, credential, enterprise, provider, body);
                    String target = provider.equals("custom") ? "https://new.zhushouzl.cloud/v1/chat/completions"
                            : "https://api.deepseek.com/chat/completions";
                    check(real.uri().toString().equals(target), "Wrong upstream URL");
                    return HttpRequest.newBuilder(real, (k,v) -> true)
                            .uri(URI.create("http://127.0.0.1:" + upstreamPort + "/" + provider)).build();
                }
            };
        }
        @Bean InternalModelController internal(AiModelService service) { return new InternalModelController(service); }
        static OpsService testOps() {
            return (OpsService) Proxy.newProxyInstance(OpsService.class.getClassLoader(), new Class[]{OpsService.class},
                    (proxy, method, args) -> {
                        check(method.getName().equals("session") && "test-ops".equals(LoginUserHolder.getUserId()), "OPS scope");
                        return null;
                    });
        }
        @Bean com.gooci.console.web.OpsAiController developers(JdbcTemplate db) {
            return new com.gooci.console.web.OpsAiController(testOps(), db, new ToolAccess(db));
        }
        @Bean OpsModelController ops(JdbcTemplate db, AiModelService models, AiProviderVault vault) {
            return new OpsModelController(testOps(), db, models, vault);
        }
    }

    static void provider(OpsModelController ops, String tenant, String name, boolean enabled, boolean clear, String key) throws Exception {
        var input = JSON.createObjectNode().put("enabled",enabled).put("clear",clear);
        if (key != null) input.put("key", key);
        var result = JSON.writeValueAsString(ops.update(tenant, name, input)) + JSON.writeValueAsString(ops.providers(tenant));
        for (String value : List.of(FIRST,NEXT,INITIAL,CUSTOM,OFFICIAL)) check(!result.contains(value), "Key in OPS response");
    }

    record Actor(String deploymentId, String userId, String enterpriseId) {}
    record Probe(int port, Actor actor, String credential, List<String> routes, String route, int status) {}
    static final Actor alice = new Actor(DA,"alice","a"), bob = new Actor(DB,"bob","b");
    static int port;
    static volatile int upstreamStatus;
    static void probe(Actor actor, List<String> routes, String route, String key) throws Exception {
        int before = hits.get();
        expectedKey = key;
        expectedRoute = route;
        int status = key == null ? 403 : upstreamStatus == 429 ? 429 : upstreamStatus == 200 ? 200 : 502;
        var input = new Probe(port, actor, actor.deploymentId().equals(DB) ? B : A, routes, route, status);
        var builder = new ProcessBuilder("node", "--experimental-transform-types", "../../ai-hub/scripts/check-gooci-models.mjs")
                .redirectError(ProcessBuilder.Redirect.INHERIT).redirectOutput(ProcessBuilder.Redirect.INHERIT);
        builder.environment().keySet().retainAll(Set.of("PATH", "TMPDIR", "LANG"));
        var node = builder.start();
        try {
            try (var out = node.getOutputStream()) { out.write(JSON.writeValueAsBytes(input)); }
            check(node.waitFor(20, TimeUnit.SECONDS) && node.exitValue() == 0, "Failed probe for " + actor.userId() + ": " + route);
            check(hits.get() == before + (key == null ? 0 : 1), "Unexpected upstream call count");
        } finally { if (node.isAlive()) node.destroyForcibly(); }
    }

    static void run(JdbcTemplate db, OpsModelController ops, AiModelService models, AiProviderVault vault) throws Exception {
        LoginUserHolder.clear();
        reject(() -> ops.providers("a"));
        reject(() -> ops.read("a"));
        LoginUserHolder.setScope("ops");
        LoginUserHolder.setUserId("test-ops");
        reject(() -> ops.providers("missing"));
        check(models.editor("b").grant().routes().equals(List.of(GPT)), "Migration lost grant");
        check(models.editor("a").grant().routes().isEmpty(), "Unexpected automatic grant");
        reject(() -> ops.save("a", new AiModelService.Grant(List.of(GPT), OFF)));
        reject(() -> ops.save("a", new AiModelService.Grant(List.of("custom/other"), "custom/other")));
        ops.save("a", new AiModelService.Grant(List.of(OFF,GPT,GROK), GPT));
        probe(alice, List.of(), OFF, null);
        provider(ops, "a", "deepseek-official", true, false, INITIAL);
        probe(alice, List.of(OFF), OFF, INITIAL);
        provider(ops, "a", "custom", true, false, FIRST);
        probe(bob, List.of(), GPT, null);
        System.out.println("PASS repeated migration, application role, OPS scope, default and missing tenant key");
        var both = List.of(GPT, GROK, OFF);
        provider(ops, "b", "custom", true, false, NEXT);
        probe(alice, both, GPT, FIRST);
        probe(bob, List.of(GPT), GPT, NEXT);
        probe(bob, List.of(GPT), OFF, null);
        var sealed = db.queryForObject("SELECT sealed_key FROM gooci_console.tr_ai_model_provider WHERE ts_enter_id='a' AND provider='custom'", String.class);
        check(sealed != null && !sealed.contains(FIRST), "Unsealed key");
        provider(ops, "a", "custom", true, false, CUSTOM);
        probe(alice, both, GPT, CUSTOM);
        probe(bob, List.of(GPT), GPT, NEXT);
        provider(ops, "a", "custom", false, false, null);
        probe(alice, List.of(OFF), GPT, null);
        probe(bob, List.of(GPT), GPT, NEXT);
        provider(ops, "a", "custom", true, false, null);
        probe(alice, both, GROK, CUSTOM);
        check(new AiProviderVault(db,random()).activeKey("a", "custom").isEmpty(), "Wrong master fallback");
        System.out.println("PASS two tenants, same route, separate keys, rotation, disable/restore and wrong master");
        ops.save("a", new AiModelService.Grant(List.of(GROK,OFF), GROK));
        probe(alice, List.of(GROK,OFF), GPT, null);
        probe(new Actor(DA,"inactive","a"), null, OFF, null);
        probe(new Actor(DA,"alice","b"), null, OFF, null);
        probe(new Actor(DB,"alice","a"), null, OFF, null);
        db.update("UPDATE gooci_console.tm_ai_policy SET service='OFF' WHERE ts_enter_id='a'");
        probe(alice, null, OFF, null);
        db.update("UPDATE gooci_console.tm_ai_policy SET service='CLASSIC' WHERE ts_enter_id='a'");
        db.update("UPDATE gooci_console.tm_app_open SET hide_flag='1' WHERE ts_enter_id='a'");
        probe(alice, null, OFF, null);
        probe(bob, List.of(GPT), GPT, NEXT);
        System.out.println("PASS single-model revocation, employee eligibility, deployment binding, policy and offline app");
        for (int error : List.of(429,500)) {
            upstreamStatus = error;
            probe(bob, List.of(GPT), GPT, NEXT);
        }
        upstreamStatus = 200;
        db.update("UPDATE gooci_console.tm_app_open SET hide_flag='0' WHERE ts_enter_id='a'");
        ops.save("b", new AiModelService.Grant(List.of(GPT,OFF), GPT));
        probe(bob,List.of(GPT),OFF,null);
        provider(ops,"b","deepseek-official",true,false,OFFICIAL);
        probe(bob,List.of(GPT,OFF),OFF,OFFICIAL);
        probe(alice,List.of(GROK,OFF),OFF,INITIAL);
        provider(ops,"a","deepseek-official",false,true,null);
        reject(() -> vault.update("a","deepseek-official",true,false,null));
        probe(alice,List.of(GROK),OFF,null);
        probe(bob,List.of(GPT,OFF),OFF,OFFICIAL);
        provider(ops,"a","custom",false,true,null);
        reject(() -> vault.update("a","custom",true,false,null));
        probe(alice,List.of(),GROK,null);
        probe(bob,List.of(GPT,OFF),GPT,NEXT);
        check(models.editor("a").grant().routes().equals(List.of(GROK,OFF)), "Clearing key modified grants");
        provider(ops,"b","deepseek-official",false,true,null);
        provider(ops,"b","custom",false,true,null);
        ops.save("b", new AiModelService.Grant(List.of(GPT), GPT));
        probe(bob,List.of(),GPT,null);
        System.out.println("PASS upstream error handling, separate official keys, tenant-only removal and preserved grants");
    }

    // Browser-only provider: echo the actual route and the last synthetic user marker.
    // A title generation call must not be mistaken for the user's streamed response.
    static void browserReply(com.sun.net.httpserver.HttpExchange exchange, com.fasterxml.jackson.databind.JsonNode request)
            throws java.io.IOException {
        String provider = exchange.getRequestURI().getPath().substring(1);
        String model = request.path("model").asText();
        String route = provider + "/" + model;
        String key = provider.equals("custom") ? CUSTOM : OFFICIAL;
        if (!Set.of(GPT, GROK, OFF).contains(route)
                || !("Bearer " + key).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                || exchange.getRequestHeaders().containsKey("X-Gooci-Deployment-Credential")) {
            invalidRequests.incrementAndGet();
            exchange.sendResponseHeaders(400, -1);
            return;
        }
        String marker = "title";
        boolean project = false;
        for (var m : request.path("messages")) {
            String role = m.path("role").asText();
            if (Set.of("system", "developer").contains(role)
                    && m.path("content").toString().contains("[GOOCI 当前自研项目] ")) project = true;
            if (!"user".equals(role)) continue;
            var matches = java.util.regex.Pattern.compile("ui-check-([a-z0-9]{12})").matcher(m.path("content").toString());
            while (matches.find()) marker = matches.group(1);
        }
        boolean stream = request.path("stream").asBoolean();
        String content = stream ? (project ? "PROJECT-" : "REPLY-") + marker + "-" + route : "Test title";
        var message = Map.of("role", "assistant", "content", content);
        var reply = JSON.createObjectNode().put("model",model).put("id","chatcmpl-" + hits.get())
                .put("created", System.currentTimeMillis() / 1000)
                .put("object", stream ? "chat.completion.chunk" : "chat.completion");
        var choice = reply.putArray("choices").addObject().put("index",0);
        choice.set(stream ? "delta" : "message", JSON.valueToTree(message));
        exchange.getResponseHeaders().set("Content-Type", stream ? "text/event-stream" : "application/json");
        exchange.sendResponseHeaders(200, 0);
        var output = exchange.getResponseBody();
        if (!stream) {
            choice.put("finish_reason", "stop");
            output.write(JSON.writeValueAsBytes(reply));
            return;
        }
        choice.putNull("finish_reason");
        output.write(("data: " + reply + "\n\n").getBytes(UTF_8));
        output.flush();
        choice.putObject("delta");
        choice.put("finish_reason", "stop");
        output.write(("data: " + reply + "\n\ndata: [DONE]\n\n").getBytes(UTF_8));
    }

    static void browser(JdbcTemplate db, AiModelService models, AiProviderVault vault) throws Exception {
        models.save("a", new AiModelService.Grant(List.of(), null));
        var builder = new ProcessBuilder("node", "../../ai-hub/scripts/check-model-browser.mjs")
                .redirectError(ProcessBuilder.Redirect.INHERIT).redirectOutput(ProcessBuilder.Redirect.INHERIT);
        builder.environment().keySet().retainAll(Set.of("PATH", "HOME", "TMPDIR", "LANG", "MODEL_UI_BUILD", "MODEL_UI_TOOLS"));
        var input = Map.of("port", port, "ops", TEST_OPS, "custom", CUSTOM, "official", OFFICIAL,
                "a", Map.of("deploymentId", DA, "credential", A, "users", List.of("alice", "amy")),
                "b", Map.of("deploymentId", DB, "credential", B, "users", List.of("bob")));
        browserMode = true;
        var node = builder.start();
        try {
            try (var out = node.getOutputStream()) { out.write(JSON.writeValueAsBytes(input)); }
            check(node.waitFor(300, TimeUnit.SECONDS) && node.exitValue() == 0, "Browser integration failed");
            check(invalidRequests.get() == 0, "Unexpected browser upstream request");
            check(db.queryForObject("SELECT count(*) FROM tr_ai_developer", Integer.class) == 0,
                    "Developer grant survived revocation");
            var codes = db.queryForList("""
                    SELECT app_code FROM tm_plant_project
                    WHERE ts_enter_id='a' AND deployment_id=? AND author_id='alice'
                    ORDER BY app_code
                    """, String.class, DA);
            check(db.queryForObject("SELECT count(*) FROM tm_plant_project", Integer.class) == 2
                    && codes.size() == 2 && codes.getFirst().matches("EXT_APP_[0-9A-F]{16}")
                    && codes.getLast().equals("EXT_MES"), "Wrong project count, tenant, owner or code after revocation");
            System.out.println("PASS projects retained after revoke, no duplicates, correct tenant, deployment and author");
            check(models.editor("a").grant().equals(new AiModelService.Grant(List.of(GPT, OFF), GPT)), "A grant changed");
            check(models.editor("b").grant().equals(new AiModelService.Grant(List.of(GPT), GPT)), "B grant changed");
            check(CUSTOM.equals(vault.activeKey("a","custom")) && OFFICIAL.equals(vault.activeKey("a","deepseek-official")), "A provider state");
            check(vault.activeKey("b","custom").isEmpty() && vault.activeKey("b","deepseek-official").isEmpty(), "B provider state");
        } finally {
            browserMode = false;
            if (node.isAlive()) {
                node.destroy();
                if (!node.waitFor(6, TimeUnit.SECONDS)) node.destroyForcibly();
            }
        }
        upstreamStatus = 200;
        probe(alice, List.of(GPT,OFF), OFF, OFFICIAL);
        probe(alice, List.of(GPT,OFF), GPT, CUSTOM);
        probe(bob, List.of(), GPT, null);
        System.out.println("PASS browser changes persisted, grants retained and only keyed routes callable");
    }

    public static void main(String[] args) throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + Integer.parseInt(args[0])
                + "/model_test?currentSchema=gooci_console&connectTimeout=4", "console_rw",
                Objects.requireNonNull(System.getenv("MODEL_TEST_PASSWORD"))));
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstreamPort = upstream.getAddress().getPort();
        upstreamStatus = 200;
        upstream.createContext("/", exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                var request = JSON.readTree(exchange.getRequestBody());
                if (browserMode) {
                    browserReply(exchange, request);
                    return;
                }
                var headers = exchange.getRequestHeaders();
                if (!("Bearer " + expectedKey).equals(headers.getFirst("Authorization"))
                        || headers.containsKey("X-Gooci-Deployment-Credential")
                        || !expectedRoute.equals(exchange.getRequestURI().getPath().substring(1) + "/" + request.path("model").asText())
                        || !request.path("stream").asBoolean() || !"test".equals(request.at("/messages/0/content").asText())) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
                exchange.sendResponseHeaders(upstreamStatus, 0);
                var stream = exchange.getResponseBody();
                if (upstreamStatus != 200) {
                    stream.write("private upstream diagnostic".getBytes(UTF_8));
                    return;
                }
                stream.write("data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\n".getBytes(UTF_8));
                stream.flush();
                stream.write("data: [DONE]\n\n".getBytes(UTF_8));
            }
        });
        upstream.start();
        try (var context = new AnnotationConfigServletWebServerApplicationContext()) {
            context.getBeanFactory().registerSingleton("jdbcTemplate", db);
            context.register(Fixture.class);
            context.refresh();
            port = context.getWebServer().getPort();
            run(db, context.getBean(OpsModelController.class), context.getBean(AiModelService.class),
                    context.getBean(AiProviderVault.class));
            if (args.length > 1 && "--browser".equals(args[1])) {
                var developers = context.getBean(com.gooci.console.web.OpsAiController.class);
                LoginUserHolder.setScope("ops");
                LoginUserHolder.setUserId("test-ops");
                reject(() -> developers.setDeveloper("a",
                        new com.gooci.console.web.OpsAiController.DeveloperChange("bob", true)));
                check(db.queryForObject("SELECT count(*) FROM tr_ai_developer", Integer.class) == 0,
                        "Unexpected initial or cross-tenant development grant");
                System.out.println("PASS OPS rejects employee from another enterprise");
                LoginUserHolder.clear();
                browser(db, context.getBean(AiModelService.class), context.getBean(AiProviderVault.class));
            }
        } finally {
            LoginUserHolder.clear();
            upstream.stop(0);
        }
    }
}
