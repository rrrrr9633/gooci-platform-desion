package com.gooci.console.service;

import com.gooci.console.security.LoginUserHolder;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ToolAccess {
    private final JdbcTemplate db;
    public ToolAccess(JdbcTemplate db) { this.db = db; }

    public record Actor(String userId, String enterprise, boolean admin) {}
    public record Tool(String id, String appCode, String appName, String entryPath, boolean online,
                       boolean general, boolean personal, String authorId, int revision, boolean granted) {
        public boolean usable(Actor actor) {
            return online && (personal ? actor.userId.equals(authorId) : actor.admin || general || granted);
        }
    }
    public record Account(String userId, String displayName) {}
    public record Grant(String appCode, String userId) {}
    public record Management(List<Tool> tools, List<Account> accounts, List<Grant> grants) {}
    static ResponseStatusException denied() { return new ResponseStatusException(HttpStatus.FORBIDDEN); }
    static ResponseStatusException invalid() { return new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    static ResponseStatusException conflict() { return new ResponseStatusException(HttpStatus.CONFLICT); }

    public Actor current(boolean admin, boolean lock) {
        if (LoginUserHolder.ops()) throw denied();
        Actor actor = actor(LoginUserHolder.getUserId(), lock);
        if (admin && !actor.admin) throw denied();
        return actor;
    }
    Actor actor(String id, boolean lock) {
        if (id == null || id.isBlank()) throw denied();
        var rows = db.query(JoinColumns.sql(db, """
            SELECT u.ID,e.ID,u.ROLE_NAME FROM TM_SYS_USER u JOIN TM_ENTER e ON u.TS_ENTER_ID={e.ID}
            WHERE u.ID=? AND u.IS_DELETE='0' AND e.IS_DELETE='0' AND e.HOLD_FLAG='0'
            """) + (lock ? " FOR UPDATE" : ""), (r,n) -> new Actor(r.getString(1),r.getString(2),
                    "企业管理员".equals(r.getString(3))), id);
        if (rows.size()!=1 || !rows.getFirst().userId.equals(id)) throw denied();
        return rows.getFirst();
    }

    public static final String ZHIGU_APP = "AI_ZHIGU";
    public record Effective(String service, boolean zhigu, boolean classic, String defaultVersion) {}

    private Effective policy(Actor actor) {
        var rows = db.query("SELECT service,zhigu,classic,default_version FROM gooci_console.ai_effective(?,?)",
                (rs, i) -> new Effective(rs.getString(1),rs.getBoolean(2),rs.getBoolean(3),rs.getString(4)),
                actor.enterprise,actor.userId);
        if (rows.size()!=1) throw denied();
        return rows.getFirst();
    }

    public Effective effective(String enterprise, String userId) {
        Actor member = actor(userId,false);
        if (!member.enterprise.equals(enterprise)) throw denied();
        Effective rights = policy(member);
        if (!"LEGACY".equals(rights.service)) return rights;
        boolean classic = catalog(member).stream().anyMatch(t ->
                com.gooci.console.common.AiFamily.HUB.equals(t.appCode) && t.usable(member));
        return new Effective("LEGACY",false,classic,classic ? "CLASSIC" : null);
    }

    private static boolean ai(Tool tool) {
        return ZHIGU_APP.equals(tool.appCode) || com.gooci.console.common.AiFamily.member(tool.appCode);
    }

    // 入口和交接凭证共用这份列表。先过滤拒绝项，防止通用工具或管理员标志越过企业策略。
    static List<Tool> applyPolicy(List<Tool> catalog, Effective policy) {
        var result = new java.util.ArrayList<Tool>();
        for (Tool t : catalog) {
            if (!ai(t)) {
                result.add(t);
                continue;
            }
            boolean zhigu = ZHIGU_APP.equals(t.appCode);
            if ("LEGACY".equals(policy.service)) {
                if (!zhigu) result.add(t);
                continue;
            }
            if ("OFF".equals(policy.service) || !(zhigu ? policy.zhigu : policy.classic)) continue;
            // 新授权只替代版本分配，仍须应用上线、满足个人所有权及子功能原权限。
            if (zhigu || com.gooci.console.common.AiFamily.HUB.equals(t.appCode)) {
                result.add(new Tool(t.id,t.appCode,t.appName,t.entryPath,t.online,t.general,t.personal,
                        t.authorId,t.revision,true));
            } else result.add(t);
        }
        return result;
    }

    List<Tool> tools(Actor actor) {
        List<Tool> catalog = catalog(actor);
        if (catalog.stream().noneMatch(ToolAccess::ai)) return catalog;
        return applyPolicy(catalog,policy(actor));
    }

    private List<Tool> catalog(Actor actor) {
        return db.query(JoinColumns.sql(db, """
            SELECT o.ID,o.APP_CODE,o.APP_NAME,o.ENTRY_PATH,o.HIDE_FLAG,p.GENERAL_FLAG,p.PERSONAL,
                   p.OWNER_ID,p.REVISION_NO,
                   EXISTS(SELECT 1 FROM TR_USER_APP_GRANT g WHERE g.TS_ENTER_ID={o.TS_ENTER_ID}
                     AND g.APP_CODE={o.APP_CODE} AND g.TM_SYS_USER_ID=? AND g.IS_DELETE='0')
            FROM TM_APP_OPEN o LEFT JOIN TM_TOOL_POLICY p ON p.TS_ENTER_ID={o.TS_ENTER_ID} AND p.OPEN_ID={o.ID}
            WHERE o.TS_ENTER_ID=? AND o.IS_DELETE='0' ORDER BY o.SORT_NO,o.ID
            """), (r,n) -> new Tool(r.getString(1),r.getString(2),r.getString(3),r.getString(4),
                    "0".equals(r.getString(5)),"1".equals(r.getString(6)),"1".equals(r.getString(7)),
                    r.getString(8),r.getInt(9),r.getBoolean(10)), actor.userId,actor.enterprise);
    }
    public List<Tool> visible() {
        Actor actor = current(false,false);
        return tools(actor).stream().filter(t -> t.usable(actor)).toList();
    }
    public Tool require(String code) {
        return visible().stream().filter(t -> t.appCode.equals(code)).findFirst().orElseThrow(ToolAccess::denied);
    }
    public Management management() {
        Actor a = current(true,false);
        var tools = tools(a).stream().filter(t -> !t.personal).toList();
        var accounts = db.query("SELECT ID,DISPLAY_NAME FROM TM_SYS_USER WHERE TS_ENTER_ID=? AND IS_DELETE='0'",
                (r,n) -> new Account(r.getString(1),r.getString(2)),a.enterprise);
        var grants = db.query(JoinColumns.sql(db, """
            SELECT g.APP_CODE,g.TM_SYS_USER_ID FROM TR_USER_APP_GRANT g
            JOIN TM_SYS_USER u ON g.TM_SYS_USER_ID={u.ID} AND g.TS_ENTER_ID={u.TS_ENTER_ID} AND u.IS_DELETE='0'
            WHERE g.TS_ENTER_ID=? AND g.IS_DELETE='0'
            """), (r,n) -> new Grant(r.getString(1),r.getString(2)),a.enterprise);
        grants.removeIf(g -> tools.stream().noneMatch(t -> t.appCode.equals(g.appCode)));
        return new Management(tools, accounts, grants);
    }

    public enum Action { GENERAL, RESTRICT, GRANT, REVOKE, ONLINE, OFFLINE }
    public record Batch(Action action, Set<String> appCodes, Set<String> userIds) {}
    @Transactional
    public void batch(Batch b) {
        Actor a = current(true,true);
        if (b.action==null || b.appCodes==null || b.appCodes.isEmpty() || b.appCodes.size()>200) throw invalid();
        boolean grant = b.action==Action.GRANT || b.action==Action.REVOKE;
        if (grant && (b.userIds==null || b.userIds.isEmpty() || b.userIds.size()>500)) throw invalid();
        if (grant) for (String uid : b.userIds) if (!actor(uid,true).enterprise.equals(a.enterprise)) throw denied();
        var catalog = tools(a);
        for (String code : b.appCodes) {
            Tool t = catalog.stream().filter(x -> !x.personal && x.appCode.equals(code)).findFirst()
                    .orElseThrow(ToolAccess::denied);
            switch (b.action) {
                case GENERAL, RESTRICT -> db.update(ToolUpsert.GENERAL.sql(db),
                        a.enterprise,t.id,b.action==Action.GENERAL ? "1":"0");
                case ONLINE, OFFLINE -> db.update("UPDATE TM_APP_OPEN SET HIDE_FLAG=? WHERE TS_ENTER_ID=? AND ID=? AND IS_DELETE='0'",
                        b.action==Action.ONLINE ? "0":"1",a.enterprise,t.id);
                case GRANT, REVOKE -> {
                    String sql = b.action==Action.GRANT ? ToolUpsert.GRANT.sql(db) : """
                            UPDATE TR_USER_APP_GRANT SET IS_DELETE='1',FUNC_ROLE_NAME=NULL,DATA_ROLE_NAME=NULL
                            WHERE TS_ENTER_ID=? AND TM_SYS_USER_ID=? AND APP_CODE=? AND IS_DELETE='0'
                            """;
                    for (String uid : b.userIds) {
                        if (b.action==Action.GRANT) {
                            db.update(sql,UUID.randomUUID().toString(),a.enterprise,uid,code,t.appName);
                        } else db.update(sql,a.enterprise,uid,code);
                    }
                }
            }
        }
    }
}
