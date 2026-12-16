package com.gooci.console.service;

import com.gooci.console.common.AiFamily;
import com.gooci.console.security.LoginUserHolder;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Loads AI modules for a deployment. Hub grant covers planted functions. */
@Service
public class CloudModuleAccess {
    private final JdbcTemplate jdbc;
    private final CloudDeploymentRegistry registry;
    private final Set<String> localModules;

    public CloudModuleAccess(JdbcTemplate jdbc, CloudDeploymentRegistry registry) {
        this(jdbc, registry, "");
    }

    @Autowired
    public CloudModuleAccess(JdbcTemplate jdbc, CloudDeploymentRegistry registry,
            @Value("${GOOCI_LOCAL_MODULES:}") String localModules) {
        this.jdbc = jdbc;
        this.registry = registry;
        this.localModules = Set.copyOf(Arrays.stream((localModules == null ? "" : localModules).split(","))
                .map(String::trim).filter(AiFamily::member).toList());
    }

    public List<String> currentAccountModules(String deploymentId) {
        String userId = LoginUserHolder.getUserId();
        if (LoginUserHolder.ops() || userId == null || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return accountModules(userId, deploymentId);
    }

    // Callers must derive userId from an authenticated identity, never a request field.
    List<String> accountModules(String userId, String deploymentId) {
        // 签发、兑换和权限复查都按部署所属企业重新计算。无有效成员或未开通不能退回旧授权。
        var policies = jdbc.query("""
                SELECT p.service,p.zhigu,p.classic,p.default_version
                FROM gooci_console.tm_sys_user u
                JOIN gooci_console.tm_enter e ON e.id=u.ts_enter_id AND e.hold_flag='0' AND e.is_delete='0'
                JOIN gooci_console.tm_cloud_deployment d ON d.ts_enter_id=e.id
                CROSS JOIN LATERAL gooci_console.ai_effective(e.id,u.id) p
                WHERE u.id=? AND u.is_delete='0' AND d.deployment_id=?
                """, (rs,n) -> new ToolAccess.Effective(rs.getString(1),rs.getBoolean(2),
                        rs.getBoolean(3),rs.getString(4)), userId,deploymentId);
        if (policies.size()!=1) return List.of();
        var rights = policies.getFirst();
        if (!"LEGACY".equals(rights.service())) {
            if (!rights.zhigu() && !rights.classic()) return List.of();
            var online = jdbc.queryForList("""
                    SELECT DISTINCT o.app_code FROM gooci_console.tm_cloud_deployment d
                    JOIN gooci_console.tm_app_open o ON o.ts_enter_id=d.ts_enter_id
                    JOIN gooci_console.tm_sys_user u ON u.ts_enter_id=d.ts_enter_id
                    WHERE d.deployment_id=? AND u.id=? AND u.is_delete='0'
                      AND o.is_delete='0' AND o.hide_flag='0' ORDER BY o.app_code
                    """,String.class,deploymentId,userId);
            return online.stream().filter(code -> ToolAccess.ZHIGU_APP.equals(code)
                            ? rights.zhigu() : rights.classic() && AiFamily.member(code))
                    .filter(code -> !registry.local() || localModules.isEmpty() || localModules.contains(code))
                    .toList();
        }
        List<String> granted = aiCodes(jdbc.queryForList(JoinColumns.sql(jdbc, """
                SELECT DISTINCT o.APP_CODE FROM TM_SYS_USER u
                JOIN TM_ENTER e ON {e.ID} = u.TS_ENTER_ID AND e.IS_DELETE = '0'
                JOIN TM_CLOUD_DEPLOYMENT d ON d.TS_ENTER_ID = {e.ID}
                JOIN TM_APP_OPEN o ON o.TS_ENTER_ID = {e.ID} AND o.IS_DELETE = '0' AND o.HIDE_FLAG = '0'
                JOIN TR_USER_APP_GRANT g ON g.TS_ENTER_ID = {e.ID} AND g.TM_SYS_USER_ID = {u.ID}
                    AND g.APP_CODE = {o.APP_CODE} AND g.IS_DELETE = '0'
                WHERE u.ID = ? AND u.IS_DELETE = '0' AND d.DEPLOYMENT_ID = ?
                ORDER BY o.APP_CODE
                """), String.class, userId, deploymentId));
        if (!granted.contains(AiFamily.HUB)) {
            return granted;
        }
        return aiCodes(jdbc.queryForList(JoinColumns.sql(jdbc, """
                SELECT DISTINCT o.APP_CODE FROM TM_SYS_USER u
                JOIN TM_ENTER e ON {e.ID} = u.TS_ENTER_ID AND e.IS_DELETE = '0'
                JOIN TM_CLOUD_DEPLOYMENT d ON d.TS_ENTER_ID = {e.ID}
                JOIN TM_APP_OPEN o ON o.TS_ENTER_ID = {e.ID} AND o.IS_DELETE = '0' AND o.HIDE_FLAG = '0'
                WHERE u.ID = ? AND u.IS_DELETE = '0' AND d.DEPLOYMENT_ID = ?
                ORDER BY o.APP_CODE
                """), String.class, userId, deploymentId));
    }

    private List<String> aiCodes(List<String> codes) {
        Stream<String> stream = codes.stream().filter(AiFamily::member);
        if (registry.local() && !localModules.isEmpty()) {
            stream = stream.filter(localModules::contains);
        }
        return stream.toList();
    }
}
