package com.gooci.console.service;

import com.gooci.console.common.ExtTargetSupport;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 同一部署的变更由企业登记行串行化；只维护该部署创建的入口。 */
@Service
public class PlantCatalog {
    private final CloudLaunchService launches;
    private final JdbcTemplate jdbc;
    private final ExtTargetSupport.Policy policy;

    public PlantCatalog(CloudLaunchService launches, JdbcTemplate jdbc,
            @Value("${gooci.ext-allow-hosts:}") String hosts,
            @Value("${gooci.ext-public-https-only:false}") boolean httpsOnly) {
        this.launches = launches;
        this.jdbc = jdbc;
        this.policy = ExtTargetSupport.policy(hosts, httpsOnly);
    }

    public record Receipt(String appCode, String entryPath, boolean hidden, String projectId) {}
    public record Project(String projectId, String authorId, String appCode) {}
    public record Registry(String deploymentId, String userId, String enterpriseId, String action,
                           java.util.List<Project> projects) {}

    /** The authenticated employee determines the enterprise. Only the workbench allocates IDs. */
    @Transactional
    public Registry projects(Cleanup request, String credential) {
        String deployment = request.deploymentId();
        String user = request.userId();
        String action = request.action();
        if (deployment == null || deployment.isBlank() || user == null || user.isBlank()
                || request.projectId() != null || request.authorId() != null
                || !("list".equals(action) || ("create".equals(action) && request.appCode() != null
                    && request.appCode().matches("EXT_[A-Z0-9_]{1,32}")))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String enterprise = launches.publicationEnterprise(deployment, credential, user);
        administrator(user, enterprise);
        if (!launches.canDevelop(deployment, user)) {
            // Personal chat uses this lookup to establish the tenant, even without development rights.
            if ("list".equals(action)) {
                return new Registry(deployment, user, enterprise, action, java.util.List.of());
            }
            throw new CloudLaunchService.PublicationDenied(CloudLaunchService.Denial.ACCESS);
        }
        if ("create".equals(action)) {
            String id = UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO TM_PLANT_PROJECT (PROJECT_ID, TS_ENTER_ID, DEPLOYMENT_ID, AUTHOR_ID, APP_CODE)
                    VALUES (?, ?, ?, ?, ?)
                    """, id, enterprise, deployment, user, request.appCode());
            return new Registry(deployment, user, enterprise, action,
                    java.util.List.of(new Project(id, user, request.appCode())));
        }
        var rows = jdbc.query("""
                SELECT PROJECT_ID, AUTHOR_ID, APP_CODE FROM TM_PLANT_PROJECT
                WHERE TS_ENTER_ID=? AND DEPLOYMENT_ID=?
                """, (rs, n) -> new Project(rs.getString(1), rs.getString(2), rs.getString(3)), enterprise, deployment);
        return new Registry(deployment, user, enterprise, action, rows);
    }

    private Project project(String id, String enterprise, String deployment, String code) {
        var matches = jdbc.query("""
                SELECT PROJECT_ID, AUTHOR_ID, APP_CODE FROM TM_PLANT_PROJECT
                WHERE PROJECT_ID=? AND TS_ENTER_ID=? AND DEPLOYMENT_ID=? FOR UPDATE
                """, (rs, n) -> new Project(rs.getString(1), rs.getString(2), rs.getString(3)), id, enterprise, deployment);
        if (matches.size() != 1 || !matches.getFirst().projectId().equals(id) || !matches.getFirst().appCode().equals(code)) {
            throw new CloudLaunchService.PublicationDenied(CloudLaunchService.Denial.OWNERSHIP);
        }
        return matches.getFirst();
    }

    private boolean administrator(String user, String enterprise) {
        var roles = jdbc.query(JoinColumns.sql(jdbc, """
                SELECT u.ID, u.ROLE_NAME FROM TM_ENTER e
                JOIN TM_SYS_USER u ON u.TS_ENTER_ID={e.ID} AND u.ID=? AND u.IS_DELETE='0'
                WHERE e.ID=? AND e.IS_DELETE='0' AND e.HOLD_FLAG='0' FOR UPDATE
                """), (rs, n) -> user.equals(rs.getString(1)) && "企业管理员".equals(rs.getString(2)), user, enterprise);
        if (roles.size() != 1) throw new CloudLaunchService.PublicationDenied(CloudLaunchService.Denial.ACCESS);
        return roles.getFirst();
    }
    private record Row(String id, String path, String target, String name, String hidden) {}

    /**
     * A cleanup decision is for one operation on one published entry, never an account-wide grant.
     * The deployment authenticates its employee session. Role, membership and publication evidence
     * are read here on every request, including after the entry has been hidden.
     */
    public record Cleanup(String deploymentId, String userId, String action, String projectId,
                          String appCode, String authorId, String reviewerId, String entryPath,
                          String targetUrl, String status) {}
    public record Decision(String deploymentId, String userId, String enterpriseId,
                           String projectId, String appCode, String action) {}

    @Transactional
    public Decision authorizeCleanup(Cleanup request, String credential) {
        String deployment = request.deploymentId();
        String user = request.userId();
        String code = request.appCode();
        if (deployment == null || deployment.isBlank() || user == null || user.isBlank()
                || request.projectId() == null || !request.projectId().matches("[0-9a-f-]{36}")
                || request.authorId() == null || request.authorId().isBlank()
                || code == null || !code.matches("EXT_[A-Z0-9_]{1,46}")
                || !("draft".equals(request.status()) || "planted".equals(request.status()) || "offline".equals(request.status()))
                || !("remove".equals(request.action()) || "unmanage".equals(request.action())
                    || ("offline".equals(request.action()) && "planted".equals(request.status())))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        String enterprise = launches.publicationEnterprise(deployment, credential, user);
        if (!administrator(user, enterprise)) throw new CloudLaunchService.PublicationDenied(CloudLaunchService.Denial.ROLE);
        Project owner = project(request.projectId(), enterprise, deployment, code);
        if (!owner.authorId().equals(request.authorId())) {
            throw new CloudLaunchService.PublicationDenied(CloudLaunchService.Denial.OWNERSHIP);
        }
        var decision = new Decision(deployment, user, enterprise, owner.projectId(), code, request.action());
        if ("draft".equals(request.status()) && (request.entryPath() == null || request.entryPath().isEmpty())
                && (request.targetUrl() == null || request.targetUrl().isEmpty())) {
            if (!jdbc.queryForList("SELECT ID FROM TM_APP_OPEN WHERE TS_ENTER_ID=? AND APP_CODE=? AND IS_DELETE='0' FOR UPDATE",
                    String.class, enterprise, code).isEmpty()) {
                throw new CloudLaunchService.PublicationDenied(CloudLaunchService.Denial.OWNERSHIP);
            }
            return decision;
        }
        if (!("/workbench/ext/" + code).equals(request.entryPath()) || request.targetUrl() == null || request.targetUrl().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var matches = jdbc.query("""
                SELECT ID, ENTRY_PATH, TARGET_URL, HIDE_FLAG, APP_CODE FROM TM_APP_OPEN
                WHERE TS_ENTER_ID=? AND APP_CODE=? AND IS_DELETE='0' FOR UPDATE
                """, (rs, n) -> owner.projectId().equals(rs.getString(1))
                        && request.entryPath().equals(rs.getString(2)) && request.targetUrl().equals(rs.getString(3))
                        && ("1".equals(rs.getString(4)) || ("planted".equals(request.status()) && "0".equals(rs.getString(4))))
                        && code.equals(rs.getString(5)), enterprise, code);
        if (matches.size() != 1 || !matches.getFirst()) {
            throw new CloudLaunchService.PublicationDenied(CloudLaunchService.Denial.OWNERSHIP);
        }
        return decision;
    }

    @Transactional
    public Receipt change(String deployment, String credential, String user, String code,
            String target, String name, String expectedPath, boolean offline, String projectId) {
        String enterprise = launches.publicationEnterprise(deployment, credential, user);
        boolean admin = administrator(user, enterprise);
        Project owner = project(projectId, enterprise, deployment, code);
        if (!owner.authorId().equals(user) && !(offline && admin)) {
            throw new CloudLaunchService.PublicationDenied(CloudLaunchService.Denial.OWNERSHIP);
        }
        String id = owner.projectId();
        if (code == null || !code.matches("EXT_[A-Z0-9_]{1,46}") || target == null || target.isBlank()
                || target.length() > 300 || !target.equals(target.strip())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (!offline && (name == null || name.isBlank() || name.length() > 80
                || ExtTargetSupport.denyReason(target, policy, false) != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "应用名称或入口地址不符合工作台规则");
        }
        String path = "/workbench/ext/" + code;
        if (!offline) {
            Integer retired = jdbc.query("SELECT 1 FROM TM_APP_CATALOG WHERE APP_CODE=? AND IS_DELETE='1' LIMIT 1",
                    rs -> rs.next() ? 1 : null, code);
            if (retired != null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该应用已废弃，不能再注册");
            }
        }
        var rows = jdbc.query("""
                SELECT ID, ENTRY_PATH, TARGET_URL, APP_NAME, HIDE_FLAG FROM TM_APP_OPEN
                WHERE TS_ENTER_ID=? AND APP_CODE=? AND IS_DELETE='0' FOR UPDATE
                """, (rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)), enterprise, code);
        if (rows.isEmpty()) {
            if (offline) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            ToolReviews.publication(jdbc, enterprise, id, user, code, name, target, null, false, admin);
            Integer sort = jdbc.queryForObject("SELECT COALESCE(MAX(SORT_NO),0)+1 FROM TM_APP_OPEN WHERE TS_ENTER_ID=?",
                    Integer.class, enterprise);
            jdbc.update("""
                    INSERT INTO TM_APP_OPEN (ID, TS_ENTER_ID, APP_CODE, APP_NAME, ENTRY_PATH, TARGET_URL,
                        SORT_NO, HIDE_FLAG, IS_DELETE, CRT_USR_ID, CRT_USR_NAME, CRT_TIME, UPD_USR_ID, UPD_USR_NAME, UPD_TIME)
                    VALUES (?,?,?,?,?,?,?,'0','0',?,'AI中台',CURRENT_TIMESTAMP,?,'AI中台',CURRENT_TIMESTAMP)
                    """, id, enterprise, code, name, path, target, sort, user, user);
        } else {
            Row row = rows.getFirst();
            if (rows.size() != 1 || !id.equals(row.id()) || !path.equals(row.path())
                    || (offline && (!path.equals(expectedPath) || !target.equals(row.target())))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            }
            if (ToolReviews.publication(jdbc, enterprise, id, user, code, name, target, row.target(), offline, admin)) {
                return new Receipt(code, path, "1".equals(row.hidden()), id);
            }
            if (!owner.authorId().equals(user) && !jdbc.queryForList(
                    "SELECT OPEN_ID FROM TM_TOOL_POLICY WHERE TS_ENTER_ID=? AND OPEN_ID=? AND PERSONAL='1'",
                    String.class, enterprise, id).isEmpty()) throw ToolAccess.denied();
            String hidden = offline ? "1" : "0";
            String label = offline ? row.name() : name;
            if (!hidden.equals(row.hidden()) || !target.equals(row.target()) || !label.equals(row.name())) {
                int changed = jdbc.update("""
                        UPDATE TM_APP_OPEN SET HIDE_FLAG=?, APP_NAME=?, TARGET_URL=?, UPD_USR_ID=?,
                            UPD_USR_NAME='AI中台', UPD_TIME=CURRENT_TIMESTAMP
                        WHERE ID=? AND TS_ENTER_ID=? AND IS_DELETE='0'
                        """, hidden, label, target, user, id, enterprise);
                if (changed != 1) throw new ResponseStatusException(HttpStatus.CONFLICT);
            }
        }
        return new Receipt(code, path, offline, id);
    }
}
