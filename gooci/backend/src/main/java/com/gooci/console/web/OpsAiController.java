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
    public record Policy(String service, String defaultVersion, List<Rule> rules) {}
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
        var rows = db.query("SELECT service,default_version FROM gooci_console.tm_ai_policy WHERE ts_enter_id=?",
                (rs, n) -> new Policy(rs.getString(1), rs.getString(2), List.of()), id);
        if (rows.isEmpty()) return new Policy("LEGACY", null, List.of());
        var rules = db.query("""
                SELECT scope,target_id,include_children,version FROM gooci_console.tr_ai_rule
                WHERE ts_enter_id=? ORDER BY scope,target_id,include_children,version
                """, (rs, n) -> new Rule(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getString(4)), id);
        return new Policy(rows.getFirst().service, rows.getFirst().defaultVersion, rules);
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

    @GetMapping("/effective")
    public ApiResult<ToolAccess.Effective> effective(@PathVariable String enterId, @RequestParam String userId) {
        authorize(enterId, false);
        return ApiResult.ok(tools.effective(enterId, userId));
    }

    static void validate(Policy policy) {
        if (policy == null || policy.service == null || policy.rules == null)
            throw new BusinessException("请填写 AI 服务及规则");
        if ("OFF".equals(policy.service)) {
            if (policy.defaultVersion != null || !policy.rules.isEmpty())
                throw new BusinessException("未开通时不能设置默认版本和规则");
            return;
        }
        if (!("CLASSIC".equals(policy.defaultVersion) || "ZHIGU".equals(policy.defaultVersion))
                || !("BOTH".equals(policy.service) || policy.service.equals(policy.defaultVersion)))
            throw new BusinessException("请选择已开通的默认版本");
        var unique = new HashSet<Rule>();
        for (Rule rule : policy.rules) {
            if (rule == null || rule.scope == null || rule.version == null || rule.targetId == null
                    || !Set.of("ALL", "DEPT", "USER").contains(rule.scope)
                    || !Set.of("ZHIGU", "CLASSIC", "BOTH").contains(rule.version)
                    || !("BOTH".equals(policy.service) || policy.service.equals(rule.version))
                    || (rule.includeChildren && !"DEPT".equals(rule.scope))
                    || ("ALL".equals(rule.scope) ? !rule.targetId.isEmpty() : rule.targetId.isBlank())
                    || rule.targetId.length() > 36 || !unique.add(rule))
                throw new BusinessException("请检查规则的范围、授权版本及重复项");
        }
    }

    @PostMapping
    @Transactional(rollbackFor = Exception.class)
    public ApiResult<Policy> save(@PathVariable String enterId, @RequestBody Policy policy) {
        authorize(enterId, true);
        validate(policy);
        db.update("""
                INSERT INTO gooci_console.tm_ai_policy (ts_enter_id,service,default_version) VALUES (?,?,?)
                ON CONFLICT (ts_enter_id) DO UPDATE SET service=excluded.service,default_version=excluded.default_version
                """, enterId,policy.service,policy.defaultVersion);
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
        return ApiResult.ok(load(enterId));
    }
}
