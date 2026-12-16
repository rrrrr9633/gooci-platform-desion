package io.dsh.runtime.control;

import io.dsh.runtime.contract.*;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

/** Opt-in tests against the user-authorized remote PostgreSQL, never a local container. */
@EnabledIfEnvironmentVariable(named = "DSH_REMOTE_PG_TESTS", matches = "true")
class ControlServiceRemotePgTest {
    private static final String SCHEMA = "dsh_rt_test_control_" + UUID.randomUUID().toString().replace("-", "");
    private static final Set<String> ALL_SCOPES = Set.of("tenant:read", "tenant:create", "member:read", "member:write",
            "app:read", "app:create", "app:manage", "action:execute");
    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static ControlService service;
    private static boolean schemaCreated;

    @BeforeAll
    static void prepareRemoteSchema() {
        String host = env("DB_MASTER_HOST", "192.168.0.223");
        if (!host.equals("192.168.0.223")) throw new IllegalStateException("Tests require the authorized remote PG host");
        String password = System.getenv("DB_MASTER_PASSWORD");
        if (password == null || password.isBlank()) throw new IllegalStateException("DB_MASTER_PASSWORD is required for remote tests");
        String url = "jdbc:postgresql://" + host + ":" + env("DB_MASTER_PORT", "5432") + "/"
                + env("DB_MASTER_DATABASE", "gooci_dsh_apps") + "?stringtype=unspecified&connectTimeout=5&socketTimeout=15";
        dataSource = new DriverManagerDataSource(url, env("DB_MASTER_USERNAME", "postgres"), password);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE SCHEMA \"" + SCHEMA + "\"");
        schemaCreated = true;
        Flyway.configure().dataSource(dataSource).schemas(SCHEMA).defaultSchema(SCHEMA).createSchemas(false)
                .locations("classpath:db/control").cleanDisabled(true).load().migrate();
        service = new ControlService(dataSource, SCHEMA);
    }

    @AfterAll
    static void removeOnlyOwnedSchema() {
        if (schemaCreated && SCHEMA.matches("dsh_rt_test_control_[a-f0-9]{32}")) {
            jdbc.execute("DROP SCHEMA \"" + SCHEMA + "\" CASCADE");
        }
    }

    @Test void sourceValidationPersistsAcrossInstancesAndSeparatesRulesContentAndTenants() {
        UUID tenant = validationTenant(), other = validationTenant();
        String source = "export default()=>42;", hash = sourceHash(source);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        SourceValidator validator = (name, text) -> calls.incrementAndGet();
        var first = new SourceValidationService(dataSource, SCHEMA, () -> validator, "test-rules-v1");
        first.ensure(tenant, "one", hash, source);
        first.ensure(tenant, "sameContentDifferentName", hash, source);
        assertEquals(1, calls.get());
        var restarted = new SourceValidationService(dataSource, SCHEMA,
                () -> (name, text) -> fail("A persisted pass must survive a service restart"), "test-rules-v1");
        restarted.ensure(tenant, "one", hash, source);
        new SourceValidationService(dataSource, SCHEMA, () -> validator, "test-rules-v2").ensure(tenant, "one", hash, source);
        first.ensure(other, "one", hash, source);
        String changed = source + "\n";
        first.ensure(tenant, "one", sourceHash(changed), changed);
        assertEquals(4, calls.get());
        assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM " + table("source_validations") + " WHERE tenant_id=?", Integer.class, tenant));
    }

    @Test void unsuccessfulOrUnavailableValidationNeverCreatesAPass() {
        UUID tenant = validationTenant();
        String source = "export default async()=>1;", hash = sourceHash(source);
        var failing = new SourceValidationService(dataSource, SCHEMA,
                () -> (name, text) -> { throw new PlatformException(ErrorCode.VALIDATION_ERROR, "invalid source"); });
        assertThrows(PlatformException.class, () -> failing.ensure(tenant, "invalid", hash, source));
        var unavailable = new SourceValidationService(dataSource, SCHEMA, () -> null);
        assertThrows(PlatformException.class, () -> unavailable.ensure(tenant, "invalid", hash, source));
        assertThrows(PlatformException.class, () -> failing.ensure(tenant, "invalid", "0".repeat(64), source));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM " + table("source_validations") + " WHERE tenant_id=?", Integer.class, tenant));
    }

    @Test void concurrentUploadsShareOneSourceInspection() throws Exception {
        UUID tenant = validationTenant();
        String source = "export default()=>7;", hash = sourceHash(source);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var validation = new SourceValidationService(dataSource, SCHEMA, () -> (name, text) -> {
            calls.incrementAndGet();
            try { Thread.sleep(100); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = java.util.stream.IntStream.range(0, 8).<Callable<Void>>mapToObj(i -> () -> {
                validation.ensure(tenant, "test", hash, source); return null;
            }).toList();
            for (var future : executor.invokeAll(tasks)) future.get();
        }
        assertEquals(1, calls.get());
    }

    private static UUID validationTenant() {
        UUID tenant = UUID.randomUUID();
        jdbc.update("INSERT INTO " + table("tenants") + " (id,name,code) VALUES (?,?,?)",
                tenant, "source-validation-test", "v" + tenant.toString().replace("-", "").substring(0, 15));
        return tenant;
    }

    private static String sourceHash(String source) {
        return AppRevisionService.sha256(source.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void migrationsStayInsideDedicatedSchemaAndCanRunAgain() {
        var result = Flyway.configure().dataSource(dataSource).schemas(SCHEMA).defaultSchema(SCHEMA)
                .locations("classpath:db/control").cleanDisabled(true).load().migrate();
        assertEquals(0, result.migrationsExecuted);
        // V8 adds persisted, versioned source validation passes.
        assertEquals(21, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = ?",
                Integer.class, SCHEMA));
        assertThrows(IllegalArgumentException.class, () -> new ControlService(dataSource, "public"));
        assertThrows(IllegalArgumentException.class, () -> new ControlService(dataSource, "x\";DROP SCHEMA public;--"));
    }

    @Test
    void identityMappingIsStableIssuerScopedAndDoesNotCreateMemberships() {
        String subject = UUID.randomUUID().toString();
        UUID principal = service.ensurePrincipal("issuer-a", subject, "Alice");
        assertEquals(principal, service.ensurePrincipal("issuer-a", subject, "Renamed"));
        assertNotEquals(principal, service.ensurePrincipal("issuer-b", subject, "Alice"));
        assertNotEquals(principal, service.ensurePrincipal("issuer-a", " " + subject, "Alice"));
        assertTrue(service.listTenants(global(principal)).isEmpty());
        assertEquals(Set.of("tenant:read", "tenant:create"), service.resolveGrant(principal, null, null));
        jdbc.update("UPDATE " + table("principals") + " SET active = false WHERE id = ?", principal);
        assertEquals(principal, service.ensurePrincipal("issuer-a", subject, "Alice"));
        assertFalse(service.isPrincipalActive(principal));
        rejected(ErrorCode.UNAUTHENTICATED, () -> service.listTenants(global(principal)));
    }

    @Test
    void concurrentIdentityExchangesCreateOnePrincipalAndNoOrphans() throws Exception {
        String issuer = "concurrent-" + UUID.randomUUID();
        var calls = new ArrayList<Callable<UUID>>();
        for (int i = 0; i < 6; i++) calls.add(() -> service.ensurePrincipal(issuer, "same-user", issuer));
        try (var executor = Executors.newFixedThreadPool(6)) {
            var results = executor.invokeAll(calls);
            UUID first = results.getFirst().get();
            for (var result : results) assertEquals(first, result.get());
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + table("principals") + " WHERE display_name = ?",
                Integer.class, issuer));
    }

    @Test
    void memberSeesOnlyGrantedAppsAndRevocationAppliesToExistingActor() {
        UUID owner = principal();
        UUID member = principal();
        var tenant = service.createTenant(global(owner), "Tenant A", tenantCode());
        var ownerActor = tenantActor(owner, tenant.id());
        assertEquals(TenantRole.OWNER, tenant.role());
        service.addMember(ownerActor, tenant.id(), member, TenantRole.MEMBER);
        var visible = service.createApp(ownerActor, tenant.id(), "Visible app", appCode());
        var hidden = service.createApp(ownerActor, tenant.id(), "Hidden app", appCode());
        service.grantApp(ownerActor, tenant.id(), visible.id(), member, AppRole.EDITOR);
        var memberActor = tenantActor(member, tenant.id());
        assertEquals(List.of(visible.id()), service.listApps(memberActor, tenant.id()).stream().map(AppView::id).toList());
        var inaccessible = assertThrows(PlatformException.class, () -> service.getApp(memberActor, tenant.id(), hidden.id()));
        var nonexistent = assertThrows(PlatformException.class, () -> service.getApp(memberActor, tenant.id(), UUID.randomUUID()));
        assertEquals(ErrorCode.NOT_FOUND, inaccessible.code());
        assertEquals(inaccessible.code(), nonexistent.code());
        assertEquals(inaccessible.getMessage(), nonexistent.getMessage());
        rejected(ErrorCode.FORBIDDEN, () -> service.createApp(memberActor, tenant.id(), "Forbidden", appCode()));
        var appActor = new RequestActor(member, "test", tenant.id(), visible.id(), service.resolveGrant(member, tenant.id(), visible.id()));
        assertEquals(AppRole.EDITOR, service.getApp(appActor, tenant.id(), visible.id()).role());
        service.revokeAppGrant(ownerActor, tenant.id(), visible.id(), member);
        rejected(ErrorCode.NOT_FOUND, () -> service.getApp(appActor, tenant.id(), visible.id()));
        assertTrue(service.listApps(memberActor, tenant.id()).isEmpty());
        service.setMemberStatus(ownerActor, tenant.id(), member, false);
        rejected(ErrorCode.FORBIDDEN, () -> service.listTenants(memberActor));
    }

    @Test
    void tokenBoundaryAndCurrentAuthorityAreBothRequiredEvenWithBroadScopes() {
        UUID owner = principal();
        var tenantA = service.createTenant(global(owner), "A", tenantCode());
        var tenantB = service.createTenant(global(owner), "B", tenantCode());
        var actorA = tenantActor(owner, tenantA.id());
        var actorB = tenantActor(owner, tenantB.id());
        var appA = service.createApp(actorA, tenantA.id(), "A1", appCode());
        var appA2 = service.createApp(actorA, tenantA.id(), "A2", appCode());
        var appB = service.createApp(actorB, tenantB.id(), "B1", appCode());
        rejected(ErrorCode.FORBIDDEN, () -> service.listApps(actorA, tenantB.id()));
        rejected(ErrorCode.NOT_FOUND, () -> service.getApp(actorA, tenantA.id(), appB.id()));
        var appToken = new RequestActor(owner, "test", tenantA.id(), appA.id(), ALL_SCOPES);
        rejected(ErrorCode.FORBIDDEN, () -> service.getApp(appToken, tenantA.id(), appA2.id()));
        rejected(ErrorCode.FORBIDDEN, () -> service.listMembers(appToken, tenantA.id()));
        rejected(ErrorCode.FORBIDDEN, () -> service.createTenant(appToken, "No", tenantCode()));
        assertEquals(1, service.listApps(appToken, tenantA.id()).size());
        var narrow = new RequestActor(owner, "test", tenantA.id(), null, Set.of("app:read"));
        rejected(ErrorCode.FORBIDDEN, () -> service.createApp(narrow, tenantA.id(), "No", appCode()));
    }

    @Test
    void ownerInvariantAndAdministratorEscalationAreEnforced() {
        UUID owner = principal();
        UUID admin = principal();
        UUID secondOwner = principal();
        var tenant = service.createTenant(global(owner), "Owners", tenantCode());
        var ownerActor = tenantActor(owner, tenant.id());
        service.addMember(ownerActor, tenant.id(), admin, TenantRole.ADMIN);
        rejected(ErrorCode.CONFLICT, () -> service.setMemberStatus(ownerActor, tenant.id(), owner, false));
        rejected(ErrorCode.CONFLICT, () -> service.addMember(ownerActor, tenant.id(), owner, TenantRole.MEMBER));
        var adminActor = tenantActor(admin, tenant.id());
        rejected(ErrorCode.FORBIDDEN, () -> service.addMember(adminActor, tenant.id(), admin, TenantRole.OWNER));
        rejected(ErrorCode.FORBIDDEN, () -> service.setMemberStatus(adminActor, tenant.id(), owner, false));
        service.addMember(ownerActor, tenant.id(), secondOwner, TenantRole.OWNER);
        service.setMemberStatus(ownerActor, tenant.id(), owner, false);
        rejected(ErrorCode.FORBIDDEN, () -> service.listMembers(ownerActor, tenant.id()));
        assertEquals(2, service.listMembers(tenantActor(secondOwner, tenant.id()), tenant.id()).stream().filter(MemberView::active).count());
    }

    @Test
    void concurrentOwnerRemovalCannotRemoveBothOwners() throws Exception {
        UUID ownerA = principal();
        UUID ownerB = principal();
        var tenant = service.createTenant(global(ownerA), "Concurrent owners", tenantCode());
        var actorA = tenantActor(ownerA, tenant.id());
        service.addMember(actorA, tenant.id(), ownerB, TenantRole.OWNER);
        var actorB = tenantActor(ownerB, tenant.id());
        List<Callable<Boolean>> calls = List.of(() -> attemptDisable(actorA, tenant.id(), ownerA),
                () -> attemptDisable(actorB, tenant.id(), ownerB));
        int successes = 0;
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (var result : executor.invokeAll(calls)) if (result.get()) successes++;
        }
        assertEquals(1, successes);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + table("tenant_members")
                + " WHERE tenant_id = ? AND role = 'OWNER' AND active", Integer.class, tenant.id()));
    }

    @Test
    void appCreationRechecksAuthorityAfterWaitingForConcurrentRevocation() throws Exception {
        UUID owner = principal();
        UUID creator = principal();
        var tenant = service.createTenant(global(owner), "Revocation ordering", tenantCode());
        service.addMember(tenantActor(owner, tenant.id()), tenant.id(), creator, TenantRole.ADMIN);
        var previouslyAuthorizedActor = tenantActor(creator, tenant.id());

        // Hold the same tenant lock used by membership changes. This lets the create request
        // finish its initial authorization but forces it to wait until revocation has committed.
        try (var blocker = dataSource.getConnection(); var executor = Executors.newSingleThreadExecutor()) {
            blocker.setAutoCommit(false);
            try {
                int blockerPid;
                try (var statement = blocker.createStatement(); var result = statement.executeQuery("SELECT pg_backend_pid()")) {
                    assertTrue(result.next());
                    blockerPid = result.getInt(1);
                }
                try (var lock = blocker.prepareStatement("SELECT id FROM " + table("tenants") + " WHERE id = ? FOR UPDATE")) {
                    lock.setObject(1, tenant.id());
                    try (var rows = lock.executeQuery()) { assertTrue(rows.next()); }
                }

                var creation = executor.submit(() -> service.createApp(previouslyAuthorizedActor, tenant.id(), "Must not exist", appCode()));
                // Observe this schema's blocked SQL, rather than depending on a timing sleep.
                await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(50)).until(() ->
                        Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity"
                                + " WHERE datname = current_database() AND wait_event_type = 'Lock'"
                                + " AND query LIKE ? AND ? = ANY(pg_blocking_pids(pid)))", Boolean.class,
                                "%SELECT id FROM " + table("tenants") + "%FOR UPDATE%", blockerPid)));
                try (var revoke = blocker.prepareStatement("UPDATE " + table("tenant_members")
                        + " SET active = false WHERE tenant_id = ? AND principal_id = ?")) {
                    revoke.setObject(1, tenant.id()); revoke.setObject(2, creator);
                    assertEquals(1, revoke.executeUpdate());
                }
                blocker.commit();
                var failure = assertThrows(ExecutionException.class, () -> creation.get(5, TimeUnit.SECONDS));
                assertInstanceOf(PlatformException.class, failure.getCause());
                assertEquals(ErrorCode.FORBIDDEN, ((PlatformException) failure.getCause()).code());
            } finally {
                blocker.rollback();
            }
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table("apps") + " WHERE tenant_id = ?", Integer.class, tenant.id()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM " + table("app_grants")
                + " WHERE tenant_id = ? AND principal_id = ?", Integer.class, tenant.id(), creator));
    }

    @Test
    void appOwnerCanManageOnlyThatAppAndCrossTenantGrantIsRejected() {
        UUID owner = principal();
        UUID appOwner = principal();
        UUID target = principal();
        UUID outsider = principal();
        var tenant = service.createTenant(global(owner), "App management", tenantCode());
        var actor = tenantActor(owner, tenant.id());
        service.addMember(actor, tenant.id(), appOwner, TenantRole.MEMBER);
        service.addMember(actor, tenant.id(), target, TenantRole.MEMBER);
        var app = service.createApp(actor, tenant.id(), "Delegated", appCode());
        var otherApp = service.createApp(actor, tenant.id(), "Private", appCode());
        service.grantApp(actor, tenant.id(), app.id(), appOwner, AppRole.OWNER);
        var appActor = new RequestActor(appOwner, "test", tenant.id(), app.id(), ALL_SCOPES);
        service.grantApp(appActor, tenant.id(), app.id(), target, AppRole.VIEWER);
        assertEquals(AppRole.VIEWER, service.getApp(tenantActor(target, tenant.id()), tenant.id(), app.id()).role());
        assertFalse(service.resolveGrant(target, tenant.id(), app.id()).contains("action:execute"));
        rejected(ErrorCode.FORBIDDEN, () -> service.grantApp(appActor, tenant.id(), otherApp.id(), target, AppRole.OWNER));
        rejected(ErrorCode.FORBIDDEN, () -> service.grantApp(actor, tenant.id(), app.id(), outsider, AppRole.VIEWER));
        service.grantApp(actor, tenant.id(), app.id(), appOwner, AppRole.VIEWER);
        rejected(ErrorCode.FORBIDDEN, () -> service.grantApp(appActor, tenant.id(), app.id(), target, AppRole.OWNER));
    }

    @Test
    void replayConsumptionIsAtomicAcrossServiceInstancesAndIssuerScoped() throws Exception {
        String jti = UUID.randomUUID().toString();
        var otherInstance = new ControlService(dataSource, SCHEMA);
        Instant expires = Instant.now().plusSeconds(120);
        var calls = new ArrayList<Callable<Boolean>>();
        for (int i = 0; i < 8; i++) {
            var instance = i % 2 == 0 ? service : otherInstance;
            calls.add(() -> instance.consumeAssertion("issuer-a", jti, expires));
        }
        int accepted = 0;
        try (var executor = Executors.newFixedThreadPool(8)) {
            for (var result : executor.invokeAll(calls)) if (result.get()) accepted++;
        }
        assertEquals(1, accepted);
        assertTrue(service.consumeAssertion("issuer-b", jti, expires));
        assertFalse(service.consumeAssertion("issuer-c", jti, Instant.now().minusSeconds(1)));
        jdbc.update("UPDATE " + table("assertion_replays") + " SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE jti = ?", jti);
        assertEquals(2, service.purgeExpiredAssertions());
    }

    private static boolean attemptDisable(RequestActor actor, UUID tenantId, UUID principalId) {
        try {
            service.setMemberStatus(actor, tenantId, principalId, false);
            return true;
        } catch (PlatformException ex) {
            assertTrue(ex.code() == ErrorCode.CONFLICT || ex.code() == ErrorCode.FORBIDDEN);
            return false;
        }
    }

    private static UUID principal() { return service.ensurePrincipal("test", UUID.randomUUID().toString(), "Test user"); }
    private static RequestActor global(UUID principalId) { return new RequestActor(principalId, "test", null, null, ALL_SCOPES); }
    private static RequestActor tenantActor(UUID principalId, UUID tenantId) { return new RequestActor(principalId, "test", tenantId, null, ALL_SCOPES); }
    private static String table(String name) { return '"' + SCHEMA + "\"." + name; }
    private static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    private static void rejected(ErrorCode code, Runnable operation) {
        assertEquals(code, assertThrows(PlatformException.class, operation::run).code());
    }

    @Test
    void tenantAndAppCodesAreValidatedUniqueAndReturned() {
        UUID owner = principal();
        String code = tenantCode();
        var tenant = service.createTenant(global(owner), "Codes", code);
        assertEquals(code, tenant.code());
        rejected(ErrorCode.CONFLICT, () -> service.createTenant(global(owner), "Again", code));
        rejected(ErrorCode.VALIDATION_ERROR, () -> service.createTenant(global(owner), "Bad", "Bad-Code"));
        rejected(ErrorCode.VALIDATION_ERROR, () -> service.createTenant(global(owner), "Reserved", "dsh"));
        var actor = tenantActor(owner, tenant.id());
        var app = service.createApp(actor, tenant.id(), "Orders", "stock-orders");
        assertEquals("stock-orders", app.code());
        rejected(ErrorCode.CONFLICT, () -> service.createApp(actor, tenant.id(), "Twice", "stock-orders"));
        rejected(ErrorCode.VALIDATION_ERROR, () -> service.createApp(actor, tenant.id(), "Bad", "Stock_Orders"));
        var other = service.createTenant(global(owner), "Other", tenantCode());
        assertEquals("stock-orders", service.createApp(tenantActor(owner, other.id()), other.id(), "Same code elsewhere", "stock-orders").code());
    }

    private static final java.util.concurrent.atomic.AtomicInteger CODES = new java.util.concurrent.atomic.AtomicInteger();
    private static String tenantCode() { return "t" + CODES.incrementAndGet(); }
    private static String appCode() { return "app-" + CODES.incrementAndGet(); }
}
