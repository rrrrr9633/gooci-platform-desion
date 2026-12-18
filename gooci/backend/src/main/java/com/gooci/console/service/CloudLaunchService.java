package com.gooci.console.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gooci.console.security.LoginUserHolder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class CloudLaunchService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final CloudDeploymentRegistry registry;
    private final CloudModuleAccess access;
    private final HubActorGate hubActor;
    private final Map<String, String> credentialHashes;
    private final String localCredential;
    private final Clock clock = Clock.systemUTC();

    public CloudLaunchService(JdbcTemplate jdbc, CloudDeploymentRegistry registry, CloudModuleAccess access,
            HubActorGate hubActor, ObjectMapper mapper, Environment environment) {
        String configured = environment.getProperty("GOOCI_CLOUD_DEPLOYMENT_CREDENTIAL_HASHES", "{}");
        this.jdbc = jdbc;
        this.registry = registry;
        this.access = access;
        this.hubActor = hubActor;
        this.tools = new ToolAccess(jdbc);
        this.localCredential = environment.getProperty("GOOCI_LOCAL_DEPLOYMENT_CREDENTIAL", "");
        try {
            credentialHashes = configured.isBlank() ? Map.of()
                    : Map.copyOf(mapper.readValue(configured, new TypeReference<Map<String, String>>() {}));
            if (credentialHashes.values().stream().anyMatch(hash -> !hash.matches("[0-9a-f]{64}") || hash.equals(hash("")))
                    || credentialHashes.values().stream().distinct().count() != credentialHashes.size()) {
                throw new IllegalArgumentException();
            }
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid GOOCI_CLOUD_DEPLOYMENT_CREDENTIAL_HASHES");
        }
        try {
            var rows = mapper.readerForListOf(Zhigu.class)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .<List<Zhigu>>readValue(environment.getProperty("GOOCI_ZHIGU_DEPLOYMENTS", "[]"));
            var ids = new java.util.HashSet<String>();
            var origins = new java.util.HashSet<String>();
            var companies = new java.util.HashSet<String>();
            for (var row : rows) {
                if (row.enterpriseId().isBlank() || !companies.add(row.enterpriseId())
                        || !java.util.UUID.fromString(row.deploymentId()).toString().equals(row.deploymentId())
                        || !ids.add(row.deploymentId()) || !origins.add(origin(row))
                        || registry.local() && registry.acceptsPublication(row.deploymentId())
                        || !localCredential.isBlank() && hash(localCredential).equals(credentialHashes.get(row.deploymentId()))) {
                    throw new IllegalArgumentException();
                }
            }
            zhigu = List.copyOf(rows);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid GOOCI_ZHIGU_DEPLOYMENTS");
        }
    }

    private final ToolAccess tools;
    private record Zhigu(String enterpriseId, String deploymentId, String publicOrigin) {}
    private final List<Zhigu> zhigu;

    private String origin(Zhigu target) {
        if (target.publicOrigin() == null || target.publicOrigin().isBlank()) throw missing();
        if (registry.local() && "http://127.0.0.1:20010".equals(target.publicOrigin())) return target.publicOrigin();
        return registry.local() ? com.gooci.console.common.LocalInstallOrigin.normalize(target.publicOrigin())
                : registry.publicOrigin(target.publicOrigin());
    }

    private Zhigu byId(String id) {
        return zhigu.stream().filter(row -> row.deploymentId().equals(id)).findFirst().orElse(null);
    }

    // Never register or update the classic one-row-per-enterprise deployment for Zhigu.
    private List<String> modules(String userId, String id) {
        var target = byId(id);
        if (target == null) {
            return access.accountModules(userId, id).stream().filter(code -> !ToolAccess.ZHIGU_APP.equals(code)).toList();
        }
        if (!credentialHashes.containsKey(id)) throw missing();
        var actor = tools.actor(userId, false);
        if (!target.enterpriseId().equals(actor.enterprise()) || tools.tools(actor).stream()
                .noneMatch(t -> ToolAccess.ZHIGU_APP.equals(t.appCode()) && t.usable(actor))) throw forbidden();
        var conflicts = jdbc.queryForList("SELECT DEPLOYMENT_ID FROM TM_CLOUD_DEPLOYMENT WHERE DEPLOYMENT_ID=? OR PUBLIC_ORIGIN=?",
                String.class, id, origin(target));
        if (!conflicts.isEmpty()) throw forbidden();
        return List.of(ToolAccess.ZHIGU_APP);
    }

    public record Launch(String publicOrigin, String code) {}
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record Identity(String userId, String appCode, List<String> modules, String enterpriseId, String deploymentId) {
        public Identity(String userId, String appCode, List<String> modules) { this(userId, appCode, modules, null, null); }
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record Access(String userId, List<String> modules, String enterpriseId, String deploymentId) {
        public Access(String userId, List<String> modules) { this(userId, modules, null, null); }
    }
    private record Ticket(String userId, String appCode, long expiresAt) {}

    @Transactional
    public Launch issue(String appCode) {
        if (!registry.available() && !registry.local()) throw missing();
        String userId = LoginUserHolder.getUserId();
        if (LoginUserHolder.ops() || userId == null || userId.isBlank()) throw forbidden();
        boolean isZhigu = ToolAccess.ZHIGU_APP.equals(appCode);
        // 先按工作台的实时可见性判定，再查部署。未授权请求不得触发本地部署登记。
        if (isZhigu || com.gooci.console.common.AiFamily.member(appCode)) {
            tools.require(appCode);
        }
        var enterprise = jdbc.query("SELECT TS_ENTER_ID FROM TM_SYS_USER WHERE ID = ? AND IS_DELETE = '0'",
                (rs, row) -> rs.getString(1), userId);
        if (enterprise.size() != 1 || enterprise.getFirst() == null || enterprise.getFirst().isBlank()) throw forbidden();
        String company = enterprise.getFirst();
        String deploymentId;
        String origin;
        if (isZhigu) {
            var target = zhigu.stream().filter(row -> company.equals(row.enterpriseId())).findFirst()
                    .orElseThrow(() -> unavailable("智谷 AI 尚未完成企业部署，请联系运营人员配置租户与成员绑定"));
            deploymentId = target.deploymentId();
            if (!credentialHashes.containsKey(deploymentId)) throw unavailable("智谷 AI 尚未配置部署认证");
            if (!modules(userId, deploymentId).contains(appCode)) throw forbidden();
            origin = origin(target);
        } else {
            var deployment = registry.available() ? registry.find(company) : registry.ensureLocal(company);
            if (deployment == null || (registry.available() ? !credentialHashes.containsKey(deployment.id()) : localCredential.isBlank()))
                throw unavailable("经典 AI 中台尚未完成部署认证");
            if (byId(deployment.id()) != null || !access.currentAccountModules(deployment.id()).contains(appCode)) throw forbidden();
            deploymentId = deployment.id();
            origin = registry.available() ? registry.publicOrigin(deployment.publicOrigin()) : deployment.publicOrigin();
            for (var row : zhigu) if (origin(row).equals(origin)) throw forbidden();
        }
        // Only the authenticated deployment may supply a redirect, never an OPS text field.
        if (addresses != null) addresses.requireMatch(company, isZhigu, origin);
        if (!isZhigu && hubActor != null) hubActor.plant(userId, appCode);
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long now = clock.millis();
        jdbc.update("DELETE FROM TR_CLOUD_LAUNCH WHERE EXPIRES_AT <= ?", now);
        jdbc.update("INSERT INTO TR_CLOUD_LAUNCH (CODE_HASH, TM_SYS_USER_ID, DEPLOYMENT_ID, APP_CODE, EXPIRES_AT) VALUES (?, ?, ?, ?, ?)",
                hash(code), userId, deploymentId, appCode, now + 60_000);
        return new Launch(origin, code);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private AiAddresses addresses;

    private static ResponseStatusException unavailable(String reason) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, reason);
    }

    public String boundOrigin(String company, boolean formal) {
        if (!registry.available() && !registry.local()) throw unavailable("未设置交付模式");
        if (formal) {
            var target = zhigu.stream().filter(r -> company.equals(r.enterpriseId())).findFirst()
                    .orElseThrow(() -> unavailable("未登记智谷部署，请完成独立租户和员工绑定"));
            if (!credentialHashes.containsKey(target.deploymentId())) throw unavailable("未配置智谷部署认证");
            String url = origin(target);
            if (!jdbc.queryForList("SELECT DEPLOYMENT_ID FROM TM_CLOUD_DEPLOYMENT WHERE DEPLOYMENT_ID=? OR PUBLIC_ORIGIN=?",
                    String.class, target.deploymentId(), url).isEmpty()) throw unavailable("与经典版部署冲突");
            return url;
        }
        var deployment = registry.find(company);
        if (deployment == null) throw unavailable("未登记经典版部署");
        if (!registry.acceptsPublication(deployment.id()) || byId(deployment.id()) != null
                || (registry.local() ? localCredential.isBlank() : !credentialHashes.containsKey(deployment.id())))
            throw unavailable("经典版部署身份或认证未就绪");
        String url = registry.local() ? deployment.publicOrigin() : registry.publicOrigin(deployment.publicOrigin());
        if (zhigu.stream().anyMatch(r -> url.equals(origin(r)))) throw unavailable("与智谷部署冲突");
        return url;
    }

    private Zhigu authenticateTarget(String id, String credential) {
        if (id == null || id.isBlank() || credential == null || credential.isBlank()) throw forbidden();
        var target = byId(id);
        if (target != null && registry.local()) {
            // The legacy local credential belongs only to the local classic deployment.
            String expected = credentialHashes.get(id);
            if (expected == null || credential.length() > 256 || !MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.US_ASCII), hash(credential).getBytes(StandardCharsets.US_ASCII))) {
                throw forbidden();
            }
        } else {
            if (registry.local() && !registry.acceptsPublication(id)) throw forbidden();
            authenticateDeployment(id, credential);
        }
        return target;
    }

    public Access snapshot(String deploymentId, String credential, String userId) {
        var target = authenticateTarget(deploymentId, credential);
        if (userId == null || userId.isBlank() || userId.length() > 128) throw forbidden();
        var allowed = modules(userId, deploymentId);
        if (allowed.isEmpty()) throw forbidden();
        if (target != null) return new Access(userId, allowed, target.enterpriseId(), deploymentId);
        // This capability is only published in the authenticated, live snapshot. It is not a launchable app.
        var visible = new java.util.ArrayList<>(allowed);
        visible.removeIf("PLANT_MANAGEMENT"::equals);
        if (visible.contains(com.gooci.console.common.AiFamily.HUB) && canDevelop(deploymentId, userId)) {
            visible.add("PLANT_MANAGEMENT");
        }
        return new Access(userId, List.copyOf(visible));
    }

    // Call only after live deployment and AI_HUB eligibility checks. No role, owner or tenant-wide fallback.
    boolean canDevelop(String deploymentId, String userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM gooci_console.tr_ai_developer g
                    JOIN gooci_console.tm_sys_user u ON u.id=g.user_id AND u.ts_enter_id=g.ts_enter_id
                    JOIN gooci_console.tm_cloud_deployment d ON d.ts_enter_id=g.ts_enter_id
                    WHERE d.deployment_id=? AND g.user_id=? AND u.is_delete='0'
                )
                """, Boolean.class, deploymentId, userId));
    }

    @Transactional
    public Identity redeem(String deploymentId, String credential, String code) {
        var target = authenticateTarget(deploymentId, credential);
        if (code == null || !code.matches("[A-Za-z0-9_-]{43}")) throw forbidden();
        String digest = hash(code);
        var tickets = jdbc.query("""
                SELECT TM_SYS_USER_ID, APP_CODE, EXPIRES_AT FROM TR_CLOUD_LAUNCH
                WHERE CODE_HASH = ? AND DEPLOYMENT_ID = ? FOR UPDATE
                """, (rs, row) -> new Ticket(rs.getString(1), rs.getString(2), rs.getLong(3)), digest, deploymentId);
        if (tickets.size() != 1) throw forbidden();
        var ticket = tickets.getFirst();
        if (ticket.expiresAt() <= clock.millis() || (target != null) != ToolAccess.ZHIGU_APP.equals(ticket.appCode())) throw forbidden();
        var modules = modules(ticket.userId(), deploymentId);
        if (!modules.contains(ticket.appCode())) throw forbidden();
        if (jdbc.update("DELETE FROM TR_CLOUD_LAUNCH WHERE CODE_HASH = ?", digest) != 1) throw forbidden();
        return target == null ? new Identity(ticket.userId(), ticket.appCode(), modules)
                : new Identity(ticket.userId(), ticket.appCode(), modules, target.enterpriseId(), deploymentId);
    }

    /** Only the cleanup endpoint publishes these categories. Other callers retain HTTP 403. */
    public enum Denial { AUTHENTICATION, EMPLOYEE, ACCESS, ROLE, OWNERSHIP }

    public static final class PublicationDenied extends ResponseStatusException {
        public final Denial reason;

        PublicationDenied(Denial reason) {
            super(HttpStatus.FORBIDDEN);
            this.reason = reason;
        }
    }

    /** 仅接受已登记部署代为提交的、当前仍有中台授权的企业员工。 */
    String publicationEnterprise(String deploymentId, String credential, String userId) {
        if (!registry.acceptsPublication(deploymentId)) throw new PublicationDenied(Denial.AUTHENTICATION);
        try {
            authenticateDeployment(deploymentId, credential);
        } catch (ResponseStatusException error) {
            if (error.getStatusCode().value() != 403) throw error;
            throw new PublicationDenied(Denial.AUTHENTICATION);
        }
        var companies = jdbc.queryForList(JoinColumns.sql(jdbc, """
                SELECT d.TS_ENTER_ID FROM TM_CLOUD_DEPLOYMENT d
                JOIN TM_SYS_USER u ON u.TS_ENTER_ID = {d.TS_ENTER_ID} AND u.IS_DELETE = '0'
                WHERE d.DEPLOYMENT_ID = ? AND u.ID = ? FOR UPDATE
                """), String.class, deploymentId, userId);
        if (companies.size() != 1 || companies.getFirst() == null || companies.getFirst().isBlank()) {
            throw new PublicationDenied(Denial.EMPLOYEE);
        }
        if (!access.accountModules(userId, deploymentId).contains(com.gooci.console.common.AiFamily.HUB)) {
            throw new PublicationDenied(Denial.ACCESS);
        }
        return companies.getFirst();
    }

    private void authenticateDeployment(String deploymentId, String credential) {
        if (!registry.available() && !registry.local()) throw missing();
        String expected = registry.available() ? credentialHashes.get(deploymentId)
                : registry.local() && !localCredential.isBlank() ? hash(localCredential) : null;
        if (expected == null || credential == null || credential.length() > 256
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                        hash(credential).getBytes(StandardCharsets.US_ASCII))) throw forbidden();
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
