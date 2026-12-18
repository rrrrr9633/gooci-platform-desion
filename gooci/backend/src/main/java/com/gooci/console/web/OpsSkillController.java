package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.common.BusinessException;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.service.OpsService;
import com.gooci.console.service.SkillLibrary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/ops/skills")
public class OpsSkillController {
    private final SkillLibrary library;
    private final OpsService ops;
    private final JdbcTemplate db;
    public OpsSkillController(SkillLibrary library, OpsService ops, JdbcTemplate db) {
        this.library=library; this.ops=ops; this.db=db;
    }
    private String operator() {
        SkillLibrary.require(LoginUserHolder.ops(),"请使用运营账号登录");
        ops.session();
        return LoginUserHolder.getUserId();
    }
    @GetMapping
    public ApiResult<?> overview() {
        operator();
        return ApiResult.ok(Map.of("tenants",db.queryForList("""
            SELECT id,enter_name AS name, enter_code AS code FROM gooci_console.tm_enter
            WHERE is_delete='0' AND id<>'@system' ORDER BY enter_name,enter_code
            """),"builtins",db.queryForList("SELECT code,enabled FROM gooci_console.tm_ai_skill_builtin ORDER BY code"),
            "pending", db.queryForList("""
            SELECT r.enterprise_id AS tenant,e.enter_name,s.name,r.skill_id,r.revision_id,r.source,r.submitted_at,
              u.display_name, u.staff_code, r.submitted_by, r.trigger_kind
            FROM gooci_console.tm_ai_skill_revision r JOIN gooci_console.tm_ai_skill s USING(enterprise_id,skill_id)
            LEFT JOIN gooci_console.tr_ai_skill_review d USING(revision_id)
            LEFT JOIN gooci_console.tm_enter e ON e.id=r.enterprise_id
            LEFT JOIN gooci_console.tm_sys_user u ON u.ts_enter_id=r.enterprise_id AND u.id=r.submitted_by AND r.source='EMPLOYEE'
            WHERE d.revision_id IS NULL ORDER BY r.submitted_at
            """)));
    }
    @GetMapping("/{tenant}/runs")
    public ApiResult<?> runs(@PathVariable String tenant) {
        operator();
        library.scope(tenant);
        SkillLibrary.require(!SkillLibrary.SYSTEM.equals(tenant), "请选择租户");
        return ApiResult.ok(db.queryForList("""
            SELECT x.task_id,x.revision_id,x.started_at,x.finished_at,x.state,s.name,
                   coalesce(u.display_name,x.user_id) AS employee,u.staff_code
              FROM gooci_console.tr_ai_script_run x
              JOIN gooci_console.tm_ai_skill_revision r USING(enterprise_id,revision_id)
              JOIN gooci_console.tm_ai_skill s USING(enterprise_id,skill_id)
              LEFT JOIN gooci_console.tm_sys_user u ON u.ts_enter_id=x.enterprise_id AND u.id=x.user_id
             WHERE x.enterprise_id=? ORDER BY x.started_at DESC,x.task_id DESC LIMIT 100
            """,tenant));
    }
    @GetMapping("/{tenant}/versions")
    public ApiResult<?> versions(@PathVariable String tenant) {
        operator(); library.scope(tenant);
        return ApiResult.ok(library.versions(tenant,null));
    }
    @GetMapping("/{tenant}/versions/{revision}")
    public ApiResult<?> view(@PathVariable String tenant,@PathVariable UUID revision) {
        operator(); library.scope(tenant);
        return ApiResult.ok(library.view(tenant,revision));
    }
    @PostMapping("/{tenant}/versions")
    public ApiResult<?> upload(@PathVariable String tenant,@RequestBody SkillLibrary.Draft draft) {
        return ApiResult.ok(library.submit(tenant,operator(),draft,true));
    }
    @PostMapping("/{tenant}/{id}/review/{revision}")
    public ApiResult<?> review(@PathVariable String tenant,@PathVariable UUID id,@PathVariable UUID revision,
                               @RequestBody SkillLibrary.Decision decision) {
        var user=operator(); library.scope(tenant);
        library.review(tenant,id,revision,user,decision);
        return ApiResult.ok(true);
    }
    @GetMapping("/{tenant}/{id}/policy")
    public ApiResult<?> policy(@PathVariable String tenant,@PathVariable UUID id) {
        operator(); library.scope(tenant);
        return ApiResult.ok(db.queryForList("""
            SELECT u.id,u.display_name AS name,u.staff_code AS code,a.allowed
            FROM gooci_console.tm_sys_user u LEFT JOIN gooci_console.tr_ai_skill_employee a
              ON a.user_id=u.id AND a.enterprise_id=u.ts_enter_id AND a.skill_id=?
            WHERE u.ts_enter_id=? AND u.is_delete='0' ORDER BY u.display_name,u.staff_code
            """,id,tenant));
    }
    @PostMapping("/{tenant}/{id}/policy")
    public ApiResult<?> policy(@PathVariable String tenant,@PathVariable UUID id,@RequestBody SkillLibrary.Policy policy) {
        operator(); library.scope(tenant);
        library.distribute(tenant,id,policy);
        return ApiResult.ok(true);
    }
    @PostMapping("/builtin/{code}")
    public ApiResult<?> toggle(@PathVariable String code,@RequestParam boolean enabled) {
        operator();
        SkillLibrary.require(db.update("UPDATE gooci_console.tm_ai_skill_builtin SET enabled=? WHERE code=?",enabled,code)==1,"未知内置能力");
        return ApiResult.ok(true);
    }
    @ExceptionHandler(Exception.class)
    public ApiResult<Void> rejected(Exception ex) {
        return ApiResult.fail(ex instanceof BusinessException ? ex.getMessage() : "智能体操作失败，请检查版本、名称或文件格式");
    }
}
