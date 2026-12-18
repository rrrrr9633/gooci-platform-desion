package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.common.BusinessException;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.service.OpsService;
import com.gooci.console.service.ToolAccess;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/ops/enters/{enterId}/ai")
public class OpsAiController {
    private final OpsService ops;
    private final JdbcTemplate db;
    private final ToolAccess tools;

    public OpsAiController(OpsService ops, JdbcTemplate db, ToolAccess tools) {
        this.ops = ops;
        this.db = db;
        this.tools = tools;
    }

    public record Rule(String scope, String targetId, boolean includeChildren, String version) {}
    public record Policy(String service, List<Rule> rules) {}
    public record Option(String id, String name, String code, String parentId) {}
    public record Options(List<Option> departments, List<Option> users) {}

    private void authorize(String id, boolean lock) {
        if (!LoginUserHolder.ops()) throw new BusinessException("请使用运营账号登录");
        ops.session();
        String sql = "SELECT id FROM gooci_console.tm_enter WHERE id=? AND is_delete='0'";
        if (db.queryForList(sql + (lock ? " FOR UPDATE" : ""), String.class, id).isEmpty()) {
            throw new BusinessException("企业不存在或已注销");
        }
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApiResult<Policy> read(@PathVariable String enterId) {
        authorize(enterId, false);
        return ApiResult.ok(load(enterId));
    }

    private Policy load(String id) {
        var rows = db.queryForList("SELECT service FROM gooci_console.tm_ai_policy WHERE ts_enter_id=?", String.class, id);
        if (rows.isEmpty() || "OFF".equals(rows.getFirst())) return new Policy("OFF", List.of());
        // 存量双端规则按应用拆开，不能把仅一端的授权复制到另一端。
        var rules = db.query("""
                SELECT DISTINCT r.scope,r.target_id,r.include_children,a.app
                FROM gooci_console.tr_ai_rule r CROSS JOIN (VALUES ('ZHIGU'), ('CLASSIC')) a(app)
                WHERE r.ts_enter_id=? AND r.version IN ('BOTH',a.app) AND ? IN ('BOTH',a.app)
                ORDER BY 4,1,2,3
                """, (rs, n) -> new Rule(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getString(4)), id, rows.getFirst());
        return new Policy(rows.getFirst(), rules);
    }

    @GetMapping("/options")
    public ApiResult<Options> options(@PathVariable String enterId) {
        authorize(enterId, false);
        var departments = db.query("""
                SELECT id,dept_name,dept_code,parent_id FROM gooci_console.tm_dept
                WHERE ts_enter_id=? AND is_delete='0' AND enable_flag='1' ORDER BY sort_no,dept_name,id
                """, (rs, n) -> new Option(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4)), enterId);
        var users = db.query("""
                SELECT id,display_name,staff_code FROM gooci_console.tm_sys_user
                WHERE ts_enter_id=? AND is_delete='0' ORDER BY display_name,id
                """, (rs, n) -> new Option(rs.getString(1),rs.getString(2),rs.getString(3),null), enterId);
        return ApiResult.ok(new Options(departments, users));
    }

    public record DeveloperChange(String userId, Boolean enabled) {}

    // Separate from the replace-all AI policy: editing ordinary AI rules must not grant development.
    @GetMapping("/developers")
    public ApiResult<List<String>> developers(@PathVariable String enterId) {
        authorize(enterId, false);
        return ApiResult.ok(db.queryForList("""
                SELECT g.user_id FROM gooci_console.tr_ai_developer g
                JOIN gooci_console.tm_sys_user u ON u.id=g.user_id AND u.ts_enter_id=g.ts_enter_id
                WHERE g.ts_enter_id=? AND u.is_delete='0' ORDER BY g.user_id
                """, String.class, enterId));
    }

    @PostMapping("/developers")
    @Transactional
    public ApiResult<List<String>> setDeveloper(@PathVariable String enterId, @RequestBody DeveloperChange change) {
        authorize(enterId, true);
        if (change == null || change.enabled() == null || change.userId() == null || change.userId().isBlank()
                || db.queryForList("""
                        SELECT id FROM gooci_console.tm_sys_user
                        WHERE ts_enter_id=? AND id=? AND is_delete='0' FOR UPDATE
                        """, String.class, enterId, change.userId()).size() != 1) {
            throw new BusinessException("请选择本企业的有效员工和开通状态");
        }
        if (change.enabled()) {
            db.update("""
                    INSERT INTO gooci_console.tr_ai_developer(ts_enter_id,user_id) VALUES (?,?)
                    ON CONFLICT (ts_enter_id,user_id) DO NOTHING
                    """, enterId, change.userId());
        } else {
            db.update("DELETE FROM gooci_console.tr_ai_developer WHERE ts_enter_id=? AND user_id=?",
                    enterId, change.userId());
        }
        return developers(enterId);
    }

    @GetMapping("/effective")
    public ApiResult<ToolAccess.Effective> effective(@PathVariable String enterId, @RequestParam String userId) {
        authorize(enterId, false);
        return ApiResult.ok(tools.effective(enterId, userId));
    }

    static void validate(Policy policy) {
        if (policy == null || policy.service == null || policy.rules == null
                || !Set.of("OFF", "CLASSIC", "ZHIGU", "BOTH").contains(policy.service))
            throw new BusinessException("请选择企业开通的 AI 服务");
        var unique = new HashSet<Rule>();
        for (Rule rule : policy.rules) {
            if (rule == null || rule.scope == null || rule.version == null || rule.targetId == null
                    || !Set.of("ALL", "DEPT", "USER").contains(rule.scope)
                    || !Set.of("ZHIGU", "CLASSIC").contains(rule.version)
                    || !("BOTH".equals(policy.service) || policy.service.equals(rule.version))
                    || (rule.includeChildren && !"DEPT".equals(rule.scope))
                    || ("ALL".equals(rule.scope) ? !rule.targetId.isEmpty() : rule.targetId.isBlank())
                    || rule.targetId.length() > 36 || !unique.add(rule))
                throw new BusinessException("请检查应用是否已开通、授权范围是否正确或重复");
        }
    }

    @PostMapping
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<Policy> save(@PathVariable String enterId, @RequestBody Policy policy) {
        authorize(enterId, true);
        validate(policy);
        db.update("""
                INSERT INTO gooci_console.tm_ai_policy (ts_enter_id,service) VALUES (?,?)
                ON CONFLICT (ts_enter_id) DO UPDATE SET service=excluded.service
                """, enterId,policy.service);
        db.update("DELETE FROM gooci_console.tr_ai_rule WHERE ts_enter_id=?", enterId);
        try {
            // check_ai_rule 校验本企业有效目标并锁定相关行。任何一条失败均回滚整组。
            for (Rule r : policy.rules) {
                db.update("""
                        INSERT INTO gooci_console.tr_ai_rule (ts_enter_id,scope,target_id,include_children,version)
                        VALUES (?,?,?,?,?)
                        """, enterId,r.scope,r.targetId,r.includeChildren,r.version);
            }
        } catch (DataIntegrityViolationException invalid) {
            throw new BusinessException("规则无效，请重新选择本企业的有效员工或部门");
        }
        syncOpenings(enterId, policy.service);
        return ApiResult.ok(load(enterId));
    }

    // 版本授权和应用开通使用同一企业锁与事务。撤权由策略实时生效；
    // 不覆盖企业原有入口、手动下线、删除标记、员工授权或子功能。
    private void syncOpenings(String enterId, String service) {
        if ("OFF".equals(service)) return;
        if ("ZHIGU".equals(service) || "BOTH".equals(service)) {
            ensureOpening(enterId, ToolAccess.ZHIGU_APP, 50);
        }
        if ("CLASSIC".equals(service) || "BOTH".equals(service)) {
            ensureOpening(enterId, com.gooci.console.common.AiFamily.HUB, 60);
        }
    }

    private void ensureOpening(String enterId, String code, int sort) {
        int added = db.update("""
                INSERT INTO gooci_console.tm_app_open
                    (id,ts_enter_id,app_code,app_name,sort_no,hide_flag,entry_path,crt_time,is_delete)
                SELECT gen_random_uuid()::text, e.id, c.app_code, c.app_name, ?, '0',
                       '/workbench/ext/' || c.app_code, now(), '0'
                  FROM gooci_console.tm_enter e CROSS JOIN gooci_console.tm_app_catalog c
                 WHERE e.id=? AND e.is_delete='0' AND e.hold_flag='0'
                   AND c.app_code=? AND c.app_kind='CORE' AND c.short_code=c.app_code
                   AND c.ts_enter_id IS NULL AND c.status_flag='listed' AND c.is_delete='0'
                   AND btrim(c.app_name)<>''
                   FOR SHARE OF c
                ON CONFLICT (ts_enter_id,app_code) DO NOTHING
                """, sort, enterId, code);
        if (added == 0 && db.queryForList("""
                SELECT id FROM gooci_console.tm_app_open WHERE ts_enter_id=? AND app_code=?
                """, String.class, enterId, code).isEmpty()) {
            throw new BusinessException("无法开通 " + code + "，请检查企业状态和内置应用目录");
        }
    }
}
