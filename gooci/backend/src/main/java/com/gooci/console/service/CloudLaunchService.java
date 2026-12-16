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
        var enterprise = jdbc.query("SELECT TS_ENTER_ID FROM TM_SYS_USER WHERE ID = ? AND IS_DELETE = '0'",
                (rs, row) -> rs.getString(1), userId);
        if (enterprise.size() != 1 || enterprise.getFirst() == null || enterprise.getFirst().isBlank()) throw forbidden();
        String company = enterprise.getFirst();
        String deploymentId;
        String origin;
        if (isZhigu) {
            var target = zhigu.stream().filter(row -> company.equals(row.enterpriseId())).findFirst()
                    .orElseThrow(CloudLaunchService::missing);
            deploymentId = target.deploymentId();
            if (!modules(userId, deploymentId).contains(appCode)) throw forbidden();
            origin = origin(target);
        } else {
            var deployment = registry.available() ? registry.find(company) : registry.ensureLocal(company);
            if (deployment == null || byId(deployment.id()) != null
                    || (registry.available() ? !credentialHashes.containsKey(deployment.id()) : localCredential.isBlank())
                    || !access.currentAccountModules(deployment.id()).contains(appCode)) throw forbidden();
            deploymentId = deployment.id();
            origin = registry.available() ? registry.publicOrigin(deployment.publicOrigin()) : deployment.publicOrigin();
            for (var row : zhigu) if (origin(row).equals(origin)) throw forbidden();
            if (hubActor != null) hubActor.plant(userId, appCode);
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long now = clock.millis();
        jdbc.update("DELETE FROM TR_CLOUD_LAUNCH WHERE EXPIRES_AT <= ?", now);
        jdbc.update("INSERT INTO TR_CLOUD_LAUNCH (CODE_HASH, TM_SYS_USER_ID, DEPLOYMENT_ID, APP_CODE, EXPIRES_AT) VALUES (?, ?, ?, ?, ?)",
                hash(code), userId, deploymentId, appCode, now + 60_000);
        return new Launch(origin, code);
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
        return target == null ? new Access(userId, allowed)
                : new Access(userId, allowed, target.enterpriseId(), deploymentId);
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
