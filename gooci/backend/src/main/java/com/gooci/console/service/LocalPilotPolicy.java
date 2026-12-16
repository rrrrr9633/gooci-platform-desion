package com.gooci.console.service;

import com.gooci.console.security.LoginUserHolder;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** One explicit local binding. The board, launch and resource checks use the same employee entitlement. */
@Component
public class LocalPilotPolicy {
    final String project, deployment, app, enterprise, target;
    private final JdbcTemplate jdbc;
    private final CloudModuleAccess modules;
    private final boolean enabled;

    LocalPilotPolicy(JdbcTemplate jdbc, CloudModuleAccess modules, Environment env) {
        this.jdbc = jdbc;
        this.modules = modules;
        deployment = env.getProperty("GOOCI_LOCAL_DEPLOYMENT_ID", "");
        app = env.getProperty("GOOCI_LOCAL_PILOT_APP_CODE", "");
        project = env.getProperty("GOOCI_LOCAL_PILOT_PROJECT_ID", "");
        enterprise = env.getProperty("GOOCI_LOCAL_PILOT_ENTERPRISE_ID", "");
        target = "http://127.0.0.1:20009/gooci/local-pilot/" + project + "/";
        enabled = "local".equals(env.getProperty("GOOCI_DELIVERY_EDITION"))
                && "http://127.0.0.1:20009".equals(env.getProperty("GOOCI_LOCAL_HARNESS_ORIGIN", "http://127.0.0.1:20009"))
                && uuid(project) && uuid(deployment) && !enterprise.isBlank()
                && app.matches("EXT_[A-Z0-9_]{1,32}") && !app.startsWith("EXT_YANWEI_");
    }

    private static boolean uuid(String id) {
        return id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    /** A reserved marker is never a direct link, including when configuration is incomplete. */
    public boolean visible(String tenant, String code, String url, boolean custom) {
        if (url == null || !url.startsWith("http://127.0.0.1:20009/gooci/local-pilot/")) return true;
        return custom && !LoginUserHolder.ops() && enterprise.equals(tenant) && app.equals(code) && target.equals(url)
                && owner(LoginUserHolder.getUserId()) != null;
    }

    String owner(String user) {
        if (!enabled || user == null || user.isBlank()) return null;
        var owners = jdbc.queryForList(JoinColumns.sql(jdbc, """
                SELECT p.AUTHOR_ID FROM TM_PLANT_PROJECT p
                JOIN TM_ENTER e ON {e.ID}=p.TS_ENTER_ID AND e.IS_DELETE='0' AND e.HOLD_FLAG='0'
                JOIN TM_CLOUD_DEPLOYMENT d ON d.TS_ENTER_ID={e.ID} AND {d.DEPLOYMENT_ID}=p.DEPLOYMENT_ID
                JOIN TM_SYS_USER u ON u.TS_ENTER_ID={e.ID} AND u.IS_DELETE='0'
                JOIN TM_APP_OPEN o ON {o.ID}=p.PROJECT_ID AND o.TS_ENTER_ID={e.ID} AND {o.APP_CODE}=p.APP_CODE
                JOIN TR_USER_APP_GRANT g ON g.TS_ENTER_ID={e.ID} AND g.APP_CODE={o.APP_CODE} AND g.IS_DELETE='0'
                  AND g.TM_SYS_USER_ID={u.ID}
                WHERE p.PROJECT_ID=? AND p.DEPLOYMENT_ID=? AND p.TS_ENTER_ID=? AND p.APP_CODE=?
                  AND u.ID=? AND o.IS_DELETE='0' AND o.HIDE_FLAG='0' AND o.ENTRY_PATH=? AND o.TARGET_URL=?
                """), String.class, project, deployment, enterprise, app, user, "/workbench/ext/" + app, target);
        if (owners.size() != 1 || owners.getFirst() == null || owners.getFirst().isBlank()) return null;
        return modules.accountModules(user, deployment).contains(com.gooci.console.common.AiFamily.HUB)
                ? owners.getFirst() : null;
    }
}
