package io.dsh.runtime.control;

import io.dsh.runtime.contract.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Authoritative, current control-plane authorization. JWT scopes only narrow this authority. */
public final class ControlService {
    /** Stands in for an absent tenant or app boundary in {@link #facts}; random UUIDs never equal it. */
    private static final UUID NONE = new UUID(0, 0);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final String prefix;

    public ControlService(DataSource dataSource, String schema) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.transaction.setTimeout(10);
        this.prefix = '"' + ControlProperties.validateSchema(schema) + "\".";
    }

    public UUID ensurePrincipal(String issuer, String subject, String displayName) {
        var checkedIssuer = text(issuer, 512, "issuer");
        var checkedSubject = text(subject, 512, "subject");
        var checkedName = text(displayName == null || displayName.isBlank() ? "User" : displayName, 160, "displayName");
        return transaction.execute(status -> {
            var existing = identity(checkedIssuer, checkedSubject);
            if (existing != null) return existing;
            var candidate = UUID.randomUUID();
            jdbc.update("INSERT INTO " + table("principals") + " (id, display_name) VALUES (?, ?)", candidate, checkedName);
            var inserted = jdbc.update("INSERT INTO " + table("external_identities")
                    + " (issuer, subject, principal_id) VALUES (?, ?, ?) ON CONFLICT (issuer, subject) DO NOTHING",
                    checkedIssuer, checkedSubject, candidate);
            if (inserted == 1) return candidate;
            // A concurrent verified exchange has already established the same identity.
            jdbc.update("DELETE FROM " + table("principals") + " WHERE id = ?", candidate);
            return identity(checkedIssuer, checkedSubject);
        });
    }

    public boolean isPrincipalActive(UUID principalId) {
        if (principalId == null) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM " + table("principals")
                + " WHERE id = ? AND active)", Boolean.class, principalId));
    }

    public List<TenantView> listTenants(RequestActor actor) {
        authorize(actor, "tenant:read");
        String sql = "SELECT t.id, t.code, t.name, t.active, t.created_at, m.role FROM " + table("tenants")
                + " t JOIN " + table("tenant_members") + " m ON m.tenant_id = t.id"
                + " WHERE m.principal_id = ? AND m.active AND t.active";
        if (actor.tenantId() != null) {
            return jdbc.query(sql + " AND t.id = ? ORDER BY t.created_at, t.id", this::tenantView,
                    actor.principalId(), actor.tenantId());
        }
        return jdbc.query(sql + " ORDER BY t.created_at, t.id", this::tenantView, actor.principalId());
    }

    /** {@code code} is immutable and unique; it prefixes the schema names of every application of the tenant. */
    public TenantView createTenant(RequestActor actor, String name, String code) {
        var checkedName = text(name, 160, "name");
        var checkedCode = code(code, TENANT_CODE, "code", "租户编码需为 2–16 位小写字母或数字，以字母开头，且不能是 dsh 或 pg");
        if (checkedCode.equals("dsh") || checkedCode.equals("pg")) throw invalidCode("code", "租户编码不能是 dsh 或 pg");
        return transaction.execute(status -> {
            authorize(actor, "tenant:create");
            requireGlobalToken(actor);
            var tenantId = UUID.randomUUID();
            try { jdbc.update("INSERT INTO " + table("tenants") + " (id, code, name) VALUES (?, ?, ?)", tenantId, checkedCode, checkedName); }
            catch (org.springframework.dao.DuplicateKeyException e) {
                throw new PlatformException(ErrorCode.CONFLICT, "租户编码 " + checkedCode + " 已被使用", Map.of("field", "code", "rule", "unique"));
            }
            jdbc.update("INSERT INTO " + table("tenant_members")
                    + " (tenant_id, principal_id, role) VALUES (?, ?, 'OWNER')", tenantId, actor.principalId());
            return jdbc.queryForObject("SELECT id, code, name, active, created_at, 'OWNER' AS role FROM "
                    + table("tenants") + " WHERE id = ?", this::tenantView, tenantId);
        });
    }

    public List<MemberView> listMembers(RequestActor actor, UUID tenantId) {
        authorize(actor, "member:read");
        requireTenantManager(actor, tenantId);
        return jdbc.query("SELECT m.principal_id, p.display_name, m.role, m.active AND p.active AS active FROM "
                + table("tenant_members") + " m JOIN " + table("principals") + " p ON p.id = m.principal_id"
                + " WHERE m.tenant_id = ? ORDER BY m.created_at, m.principal_id", this::memberView, tenantId);
    }

    /** Add or update a membership. Only an OWNER can assign or modify OWNER memberships. */
    public MemberView addMember(RequestActor actor, UUID tenantId, UUID principalId, TenantRole role) {
        requireValue(principalId, "principalId");
        requireValue(role, "role");
        return transaction.execute(status -> {
            authorize(actor, "member:write");
            requireTenantBoundary(actor, tenantId);
            lockTenant(tenantId);
            var managerRole = requireTenantManager(actor, tenantId);
            requireActivePrincipal(principalId);
            var previous = membership(tenantId, principalId);
            requireOwnerChangeAuthority(managerRole, previous, role);
            if (previous != null && previous.role() == TenantRole.OWNER && previous.active() && role != TenantRole.OWNER) {
                protectLastOwner(tenantId, principalId);
            }
            jdbc.update("INSERT INTO " + table("tenant_members")
                    + " (tenant_id, principal_id, role, active) VALUES (?, ?, ?, true)"
                    + " ON CONFLICT (tenant_id, principal_id) DO UPDATE SET role = EXCLUDED.role, active = true",
                    tenantId, principalId, role.name());
            return member(tenantId, principalId);
        });
    }

    public void setMemberStatus(RequestActor actor, UUID tenantId, UUID principalId, boolean active) {
        requireValue(principalId, "principalId");
        transaction.executeWithoutResult(status -> {
            authorize(actor, "member:write");
            requireTenantBoundary(actor, tenantId);
            lockTenant(tenantId);
            var managerRole = requireTenantManager(actor, tenantId);
            var previous = membership(tenantId, principalId);
            if (previous == null) throw failure(ErrorCode.NOT_FOUND, "Membership not found");
            requireOwnerChangeAuthority(managerRole, previous, previous.role());
            if (active) requireActivePrincipal(principalId);
            if (!active && previous.active() && previous.role() == TenantRole.OWNER) protectLastOwner(tenantId, principalId);
            jdbc.update("UPDATE " + table("tenant_members") + " SET active = ? WHERE tenant_id = ? AND principal_id = ?",
                    active, tenantId, principalId);
        });
    }

    /** {@code code} is immutable, unique in the tenant, and equals the {@code code} of the application's app.json. */
    public AppView createApp(RequestActor actor, UUID tenantId, String name, String code) {
        var checkedName = text(name, 160, "name");
        var checkedCode = code(code, APP_CODE, "code", "应用编码需为 2–32 位小写字母、数字或连字符，以字母开头");
        return transaction.execute(status -> {
            authorize(actor, "app:create");
            requireTenantBoundary(actor, tenantId);
            // Serialize with membership/role updates, then re-read authority after any lock wait.
            lockTenant(tenantId);
            requireTenantManager(actor, tenantId);
            var appId = UUID.randomUUID();
            try { jdbc.update("INSERT INTO " + table("apps") + " (id, tenant_id, code, name) VALUES (?, ?, ?, ?)", appId, tenantId, checkedCode, checkedName); }
            catch (org.springframework.dao.DuplicateKeyException e) {
                throw new PlatformException(ErrorCode.CONFLICT, "应用编码 " + checkedCode + " 在租户内已被使用", Map.of("field", "code", "rule", "unique"));
            }
            jdbc.update("INSERT INTO " + table("app_grants") + " (tenant_id, app_id, principal_id, role) VALUES (?, ?, ?, 'OWNER')",
                    tenantId, appId, actor.principalId());
            return app(tenantId, appId, AppRole.OWNER);
        });
    }

    public List<AppView> listApps(RequestActor actor, UUID tenantId) {
        authorize(actor, "app:read");
        requireTenantBoundary(actor, tenantId);
        var tenantRole = requireMembership(actor.principalId(), tenantId);
        if (actor.appId() != null) return List.of(getApp(actor, tenantId, actor.appId()));
        if (isManager(tenantRole)) {
            return jdbc.query("SELECT a.*, 'OWNER' AS effective_role FROM " + table("apps")
                    + " a WHERE a.tenant_id = ? AND a.active ORDER BY a.created_at, a.id", this::appView, tenantId);
        }
        return jdbc.query("SELECT a.*, g.role AS effective_role FROM " + table("apps")
                + " a JOIN " + table("app_grants") + " g ON g.app_id = a.id AND g.tenant_id = a.tenant_id"
                + " WHERE a.tenant_id = ? AND a.active AND g.principal_id = ? AND g.active ORDER BY a.created_at, a.id",
                this::appView, tenantId, actor.principalId());
    }

    public AppView getApp(RequestActor actor, UUID tenantId, UUID appId) {
        authorize(actor, "app:read");
        requireAppBoundary(actor, tenantId, appId);
        var role = effectiveAppRole(actor.principalId(), tenantId, appId);
        return app(tenantId, appId, role);
    }

    public void grantApp(RequestActor actor, UUID tenantId, UUID appId, UUID principalId, AppRole role) {
        requireValue(principalId, "principalId");
        requireValue(role, "role");
        transaction.executeWithoutResult(status -> {
            authorize(actor, "app:manage");
            requireAppBoundary(actor, tenantId, appId);
            lockTenant(tenantId);
            requireAppManager(actor, tenantId, appId);
            requireActivePrincipal(principalId);
            requireMembership(principalId, tenantId);
            jdbc.update("INSERT INTO " + table("app_grants")
                    + " (tenant_id, app_id, principal_id, role, active) VALUES (?, ?, ?, ?, true)"
                    + " ON CONFLICT (app_id, principal_id) DO UPDATE SET role = EXCLUDED.role, active = true",
                    tenantId, appId, principalId, role.name());
        });
    }

    public void revokeAppGrant(RequestActor actor, UUID tenantId, UUID appId, UUID principalId) {
        requireValue(principalId, "principalId");
        transaction.executeWithoutResult(status -> {
            authorize(actor, "app:manage");
            requireAppBoundary(actor, tenantId, appId);
            lockTenant(tenantId);
            requireAppManager(actor, tenantId, appId);
            jdbc.update("UPDATE " + table("app_grants")
                    + " SET active = false WHERE tenant_id = ? AND app_id = ? AND principal_id = ?", tenantId, appId, principalId);
        });
    }

    /** Compute currently available scopes when minting a constrained token. Never accepts caller roles. */
    public Set<String> resolveGrant(UUID principalId, UUID tenantId, UUID appId) {
        return resolveAccess(principalId, tenantId, appId).scopes();
    }

    /** Scopes an access token may carry now, and the roles they derive from. */
    public record Access(Set<String> scopes, RequestActor.Verified verified) {}

    /** {@link #resolveGrant} with the roles it read, in one control-plane round trip. */
    public Access resolveAccess(UUID principalId, UUID tenantId, UUID appId) {
        if (tenantId == null) {
            requireActivePrincipal(principalId);
            if (appId != null) throw failure(ErrorCode.VALIDATION_ERROR, "appId requires tenantId");
            return new Access(Set.of("tenant:read", "tenant:create"), new RequestActor.Verified(null, null));
        }
        var facts = facts(principalId, tenantId, appId);
        if (!facts.principalActive()) throw failure(ErrorCode.UNAUTHENTICATED, "Active principal required");
        var tenantRole = membership(facts);
        var scopes = new HashSet<>(Set.of("tenant:read", "app:read"));
        AppRole appRole = null;
        if (appId == null) {
            if (isManager(tenantRole)) scopes.addAll(Set.of("member:read", "member:write", "app:create", "app:manage", "action:execute", "datasource:manage", "schema:manage", "data:read", "data:write"));
        } else {
            appRole = appRole(facts);
            scopes.add("data:read");
            if (appRole == AppRole.OWNER) scopes.addAll(Set.of("app:manage", "schema:manage"));
            if (appRole != AppRole.VIEWER) scopes.addAll(Set.of("action:execute", "data:write"));
        }
        return new Access(Set.copyOf(scopes), new RequestActor.Verified(tenantRole, appRole));
    }

    public void authorizeTenantData(RequestActor actor, UUID tenantId) {
        authorize(actor, "datasource:manage");
        requireTenantManager(actor, tenantId);
    }

    public void authorizeAppData(RequestActor actor, UUID tenantId, UUID appId, String scope) {
        if (!Set.of("schema:manage", "data:read", "data:write").contains(scope)) throw new IllegalArgumentException("Unknown data scope");
        authorize(actor, scope);
        requireAppBoundary(actor, tenantId, appId);
        var role = appRole(actor, tenantId, appId);
        if ((scope.equals("schema:manage") && role != AppRole.OWNER) || (scope.equals("data:write") && role == AppRole.VIEWER))
            throw failure(ErrorCode.FORBIDDEN, "Data permission required");
    }

    /** Developer operations on an application: app:read for any grant, action:execute for OWNER and EDITOR. */
    public AppRole authorizeAppAction(RequestActor actor, UUID tenantId, UUID appId, String scope) {
        if (!Set.of("app:read", "action:execute").contains(scope)) throw new IllegalArgumentException("Unknown app scope");
        authorize(actor, scope);
        requireAppBoundary(actor, tenantId, appId);
        var role = appRole(actor, tenantId, appId);
        if (scope.equals("action:execute") && role == AppRole.VIEWER) throw failure(ErrorCode.FORBIDDEN, "Function execution permission required");
        return role;
    }

    /** Publishing and rolling back change prod: application OWNER with app:manage. */
    public void authorizePublish(RequestActor actor, UUID tenantId, UUID appId) {
        authorize(actor, "app:manage");
        requireAppBoundary(actor, tenantId, appId);
        requireAppManager(actor, tenantId, appId);
    }

    /**
     * Prod calls for a publish link: only the DSH service identity (no principal) with {@code publish:call}, bound to
     * exactly this tenant and application. Developer tokens cannot reach prod, so link switches and limits hold.
     */
    public void authorizePublishCall(RequestActor actor, UUID tenantId, UUID appId) {
        if (actor == null) throw failure(ErrorCode.UNAUTHENTICATED, "Authentication required");
        if (actor.principalId() != null || actor.clientId() == null)
            throw new PlatformException(ErrorCode.FORBIDDEN, "prod 接口只接受 DSH 服务身份", Map.of("rule", "service_only",
                    "hint", "已发布应用经 DSH 插件的发布链接调用；开发时用 dev 接口"));
        actor.requireScope("publish:call");
        requireValue(tenantId, "tenantId"); requireValue(appId, "appId");
        if (!tenantId.equals(actor.tenantId()) || !appId.equals(actor.appId())) throw failure(ErrorCode.FORBIDDEN, "Token app boundary mismatch");
        // Authentication of this request already found the token's application active.
        if (actor.verified() == null && !isAppActive(tenantId, appId)) throw failure(ErrorCode.NOT_FOUND, "App not found in tenant");
    }

    /** The application and its tenant exist and are active. */
    public boolean isAppActive(UUID tenantId, UUID appId) {
        if (tenantId == null || appId == null) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM " + table("apps") + " a JOIN " + table("tenants")
                + " t ON t.id = a.tenant_id WHERE a.id = ? AND a.tenant_id = ? AND a.active AND t.active)", Boolean.class, appId, tenantId));
    }

    /** Atomically consume a verified assertion once, including across API instances. */
    public boolean consumeAssertion(String namespace, String jti, Instant expiry) {
        var checkedNamespace = text(namespace, 512, "namespace");
        var checkedJti = text(jti, 300, "jti");
        if (expiry == null || !expiry.isAfter(Instant.now())) return false;
        return Boolean.TRUE.equals(transaction.execute(status -> {
            jdbc.update("DELETE FROM " + table("assertion_replays")
                    + " WHERE namespace = ? AND jti = ? AND expires_at <= CURRENT_TIMESTAMP", checkedNamespace, checkedJti);
            return jdbc.update("INSERT INTO " + table("assertion_replays")
                    + " (namespace, jti, expires_at) VALUES (?, ?, ?) ON CONFLICT (namespace, jti) DO NOTHING",
                    checkedNamespace, checkedJti, Timestamp.from(expiry)) == 1;
        }));
    }

    public int purgeExpiredAssertions() {
        return jdbc.update("DELETE FROM " + table("assertion_replays") + " WHERE expires_at <= CURRENT_TIMESTAMP");
    }

    private void authorize(RequestActor actor, String scope) {
        if (actor == null) throw failure(ErrorCode.UNAUTHENTICATED, "Authentication required");
        if (actor.principalId() != null && actor.verified() != null) {
            // Authentication of this request read exactly these facts: active principal, membership and app role.
            actor.requireScope(scope);
            return;
        }
        var facts = facts(actor.principalId(), actor.tenantId(), actor.appId());
        if (!facts.principalActive()) throw failure(ErrorCode.UNAUTHENTICATED, "Active principal required");
        actor.requireScope(scope);
        if (actor.tenantId() != null) membership(facts);
        if (actor.appId() != null) {
            if (actor.tenantId() == null) throw failure(ErrorCode.FORBIDDEN, "Invalid token boundary");
            appRole(facts);
        }
    }

    /** Principal, membership, application and grant facts in one round trip; a missing boundary matches nothing. */
    private record Facts(boolean principalActive, TenantRole tenantRole, boolean appActive, AppRole grant) {}

    private Facts facts(UUID principalId, UUID tenantId, UUID appId) {
        UUID tenant = tenantId == null ? NONE : tenantId, app = appId == null ? NONE : appId;
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM " + table("principals") + " WHERE id = ? AND active),"
                + " (SELECT m.role FROM " + table("tenant_members") + " m JOIN " + table("tenants") + " t ON t.id = m.tenant_id JOIN "
                + table("principals") + " p ON p.id = m.principal_id WHERE m.tenant_id = ? AND m.principal_id = ? AND m.active AND t.active AND p.active),"
                + " EXISTS (SELECT 1 FROM " + table("apps") + " WHERE id = ? AND tenant_id = ? AND active),"
                + " (SELECT role FROM " + table("app_grants") + " WHERE tenant_id = ? AND app_id = ? AND principal_id = ? AND active LIMIT 1)",
                (rs, row) -> new Facts(rs.getBoolean(1), rs.getString(2) == null ? null : TenantRole.valueOf(rs.getString(2)), rs.getBoolean(3),
                        rs.getString(4) == null ? null : AppRole.valueOf(rs.getString(4))),
                principalId == null ? NONE : principalId, tenant, principalId == null ? NONE : principalId, app, tenant, tenant, app,
                principalId == null ? NONE : principalId);
    }

    private static TenantRole membership(Facts facts) {
        if (facts.tenantRole() == null) throw failure(ErrorCode.FORBIDDEN, "Active tenant membership required");
        return facts.tenantRole();
    }

    private static AppRole appRole(Facts facts) {
        membership(facts);
        if (!facts.appActive()) throw failure(ErrorCode.NOT_FOUND, "App not found in tenant");
        if (isManager(facts.tenantRole())) return AppRole.OWNER;
        // Do not disclose whether an app exists to a tenant member who cannot access it.
        if (facts.grant() == null) throw failure(ErrorCode.NOT_FOUND, "App not found in tenant");
        return facts.grant();
    }

    /** The role read while authenticating this request when it is for the token's own application, else a fresh read. */
    private AppRole appRole(RequestActor actor, UUID tenantId, UUID appId) {
        var verified = actor.verified();
        if (actor.principalId() != null && verified != null && verified.appRole() != null
                && tenantId.equals(actor.tenantId()) && appId.equals(actor.appId())) return verified.appRole();
        return effectiveAppRole(actor.principalId(), tenantId, appId);
    }

    private void requireGlobalToken(RequestActor actor) {
        if (actor.tenantId() != null || actor.appId() != null) throw failure(ErrorCode.FORBIDDEN, "Global identity token required");
    }

    private void requireTenantBoundary(RequestActor actor, UUID tenantId) {
        requireValue(tenantId, "tenantId");
        if (actor.tenantId() != null && !actor.tenantId().equals(tenantId)) throw failure(ErrorCode.FORBIDDEN, "Token tenant boundary mismatch");
    }

    private void requireAppBoundary(RequestActor actor, UUID tenantId, UUID appId) {
        requireTenantBoundary(actor, tenantId);
        requireValue(appId, "appId");
        if (actor.appId() != null && !actor.appId().equals(appId)) throw failure(ErrorCode.FORBIDDEN, "Token app boundary mismatch");
    }

    private TenantRole requireTenantManager(RequestActor actor, UUID tenantId) {
        requireTenantBoundary(actor, tenantId);
        if (actor.appId() != null) throw failure(ErrorCode.FORBIDDEN, "App token cannot manage a tenant");
        var role = requireMembership(actor.principalId(), tenantId);
        if (!isManager(role)) throw failure(ErrorCode.FORBIDDEN, "Tenant management permission required");
        return role;
    }

    private void requireAppManager(RequestActor actor, UUID tenantId, UUID appId) {
        if (effectiveAppRole(actor.principalId(), tenantId, appId) != AppRole.OWNER) {
            throw failure(ErrorCode.FORBIDDEN, "App management permission required");
        }
    }

    private TenantRole requireMembership(UUID principalId, UUID tenantId) {
        requireValue(tenantId, "tenantId");
        var roles = jdbc.query("SELECT m.role FROM " + table("tenant_members") + " m JOIN " + table("tenants")
                + " t ON t.id = m.tenant_id JOIN " + table("principals") + " p ON p.id = m.principal_id"
                + " WHERE m.tenant_id = ? AND m.principal_id = ? AND m.active AND t.active AND p.active",
                (rs, row) -> TenantRole.valueOf(rs.getString(1)), tenantId, principalId);
        if (roles.isEmpty()) throw failure(ErrorCode.FORBIDDEN, "Active tenant membership required");
        return roles.getFirst();
    }

    private AppRole effectiveAppRole(UUID principalId, UUID tenantId, UUID appId) {
        requireValue(appId, "appId");
        requireValue(tenantId, "tenantId");
        return appRole(facts(principalId, tenantId, appId));
    }

    private void requireActivePrincipal(UUID principalId) {
        if (!isPrincipalActive(principalId)) throw failure(ErrorCode.UNAUTHENTICATED, "Active principal required");
    }

    private void lockTenant(UUID tenantId) {
        var ids = jdbc.query("SELECT id FROM " + table("tenants") + " WHERE id = ? AND active FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), tenantId);
        if (ids.isEmpty()) throw failure(ErrorCode.NOT_FOUND, "Tenant not found");
    }

    private void protectLastOwner(UUID tenantId, UUID principalId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table("tenant_members") + " m JOIN "
                + table("principals") + " p ON p.id = m.principal_id WHERE m.tenant_id = ? AND m.principal_id <> ?"
                + " AND m.role = 'OWNER' AND m.active AND p.active", Integer.class, tenantId, principalId);
        if (count == null || count == 0) throw failure(ErrorCode.CONFLICT, "Cannot remove the last active tenant owner");
    }

    private void requireOwnerChangeAuthority(TenantRole managerRole, Membership previous, TenantRole nextRole) {
        if (managerRole != TenantRole.OWNER && (nextRole == TenantRole.OWNER || (previous != null && previous.role() == TenantRole.OWNER))) {
            throw failure(ErrorCode.FORBIDDEN, "Only a tenant owner can manage owner memberships");
        }
    }

    private Membership membership(UUID tenantId, UUID principalId) {
        var rows = jdbc.query("SELECT role, active FROM " + table("tenant_members") + " WHERE tenant_id = ? AND principal_id = ?",
                (rs, row) -> new Membership(TenantRole.valueOf(rs.getString("role")), rs.getBoolean("active")), tenantId, principalId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private MemberView member(UUID tenantId, UUID principalId) {
        return jdbc.queryForObject("SELECT m.principal_id, p.display_name, m.role, m.active AND p.active AS active FROM "
                + table("tenant_members") + " m JOIN " + table("principals")
                + " p ON p.id = m.principal_id WHERE m.tenant_id = ? AND m.principal_id = ?", this::memberView, tenantId, principalId);
    }

    private AppView app(UUID tenantId, UUID appId, AppRole role) {
        return jdbc.queryForObject("SELECT a.*, ? AS effective_role FROM " + table("apps")
                + " a WHERE a.id = ? AND a.tenant_id = ? AND a.active", this::appView, role.name(), appId, tenantId);
    }

    private UUID identity(String issuer, String subject) {
        var ids = jdbc.query("SELECT principal_id FROM " + table("external_identities") + " WHERE issuer = ? AND subject = ?",
                (rs, row) -> rs.getObject(1, UUID.class), issuer, subject);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private TenantView tenantView(ResultSet rs, int row) throws SQLException {
        return new TenantView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"), TenantRole.valueOf(rs.getString("role")),
                rs.getBoolean("active"), rs.getTimestamp("created_at").toInstant());
    }

    private MemberView memberView(ResultSet rs, int row) throws SQLException {
        return new MemberView(rs.getObject("principal_id", UUID.class), rs.getString("display_name"),
                TenantRole.valueOf(rs.getString("role")), rs.getBoolean("active"));
    }

    private AppView appView(ResultSet rs, int row) throws SQLException {
        return new AppView(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("code"), rs.getString("name"),
                AppRole.valueOf(rs.getString("effective_role")), rs.getBoolean("active"), rs.getTimestamp("created_at").toInstant());
    }

    private String table(String name) { return prefix + name; }
    private static final java.util.regex.Pattern TENANT_CODE = java.util.regex.Pattern.compile("[a-z][a-z0-9]{1,15}");
    private static final java.util.regex.Pattern APP_CODE = java.util.regex.Pattern.compile("[a-z][a-z0-9-]{1,31}");
    private static String code(String value, java.util.regex.Pattern pattern, String field, String message) {
        if (value == null || !pattern.matcher(value).matches()) throw invalidCode(field, message);
        return value;
    }
    private static PlatformException invalidCode(String field, String message) {
        return new PlatformException(ErrorCode.VALIDATION_ERROR, message, Map.of("field", field, "rule", "code"));
    }
    private static boolean isManager(TenantRole role) { return role == TenantRole.OWNER || role == TenantRole.ADMIN; }
    private static PlatformException failure(ErrorCode code, String message) { return new PlatformException(code, message); }
    private static void requireValue(Object value, String name) {
        if (value == null) throw failure(ErrorCode.VALIDATION_ERROR, name + " is required");
    }
    private static String text(String value, int max, String name) {
        if (value == null || value.isBlank() || value.length() > max) throw failure(ErrorCode.VALIDATION_ERROR, "Invalid " + name);
        // Issuer, subject and jti are opaque identifiers: never normalize them into another identity.
        return value;
    }
    private record Membership(TenantRole role, boolean active) {}
}
