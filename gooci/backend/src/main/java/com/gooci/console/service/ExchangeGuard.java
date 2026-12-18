package com.gooci.console.service;

import com.gooci.console.common.AiFamily;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.gooci.console.service.SkillLibrary.require;

/** Only authenticated resolve/begin may create a task. A use-log row alone is not a lease. */
@Service
public class ExchangeGuard {
    public record Owner(String deployment, String tenant, String user, String session) {
        public Owner {
            require(deployment!=null && !deployment.isBlank() && user!=null && !user.isBlank()
                    && tenant!=null && !tenant.isBlank() && !SkillLibrary.SYSTEM.equals(tenant)
                    && session!=null && session.matches("[A-Za-z0-9_.:@-]{1,160}"),"会话身份无效");
        }
    }
    public record Scope(Owner owner, UUID task, UUID version) {
        Scope version(UUID id) { return new Scope(owner,task,id); }
    }
    record Grants(boolean input, boolean output, boolean query, boolean write) {}
    private final JdbcTemplate db;
    private final ToolAccess access;
    private final CloudModuleAccess modules;
    public ExchangeGuard(JdbcTemplate db, ToolAccess access, CloudModuleAccess modules) {
        this.db=db; this.access=access; this.modules=modules;
    }

    ToolAccess.Actor member(Owner o, boolean lock) {
        var actor=access.actor(o.user(),lock);
        require(actor.enterprise().equals(o.tenant()) && modules.accountModules(o.user(),o.deployment()).contains(AiFamily.HUB),
                "员工权限已变化");
        return actor;
    }

    @Transactional
    public Scope bind(Owner o, UUID task, List<UUID> selected) {
        require(task!=null && !selected.isEmpty() && selected.size()<=8,"任务或选择无效");
        member(o,true);
        var s=new Scope(o,task,null);
        UUID[] ids=selected.stream().sorted().toArray(UUID[]::new);
        db.update("""
            INSERT INTO gooci_console.tr_ai_exchange_task(task_id,deployment_id,enterprise_id,user_id,session_id,revisions)
            VALUES(?,?,?,?,?,CAST(? AS uuid[])) ON CONFLICT DO NOTHING
            """,task,o.deployment(),o.tenant(),o.user(),o.session(),ids);
        require(!db.queryForList("""
            SELECT 1 FROM gooci_console.tr_ai_exchange_task WHERE task_id=? AND deployment_id=?
            AND enterprise_id=? AND user_id=? AND session_id=? AND revisions=CAST(? AS uuid[])
            AND closed_at IS NULL AND expires_at>clock_timestamp() FOR UPDATE
            """,task,o.deployment(),o.tenant(),o.user(),o.session(),ids).isEmpty(),"任务已结束或绑定不一致");
        for(UUID id:ids) grants(s.version(id),true);
        audit(s,"gateway","bind",null,null,"ok");
        return s;
    }

    void active(Scope s, boolean lock) {
        Owner o=s.owner();
        require(s.task()!=null && !db.queryForList("""
            SELECT 1 FROM gooci_console.tr_ai_exchange_task WHERE task_id=? AND deployment_id=?
            AND enterprise_id=? AND user_id=? AND session_id=? AND closed_at IS NULL
            AND expires_at>clock_timestamp()
            """+(lock?" FOR UPDATE":""),s.task(),o.deployment(),o.tenant(),o.user(),o.session()).isEmpty(),"任务不可用");
    }

    // OPS distribution locks the parent skill before changing employee overrides. Read the
    // function in a fresh statement after acquiring that lock, not in a stale join snapshot.
    Grants grants(Scope s, boolean lock) {
        Owner o=s.owner();
        require(s.version()!=null && s.task()!=null,"缺少审核版本或任务");
        if(lock) require(!db.queryForList("""
            SELECT 1 FROM gooci_console.tm_ai_skill WHERE enterprise_id=? AND published_revision=? FOR SHARE
            """,o.tenant(),s.version()).isEmpty(),"智能体版本不可用");
        var rows=db.query("""
            SELECT d.allow_input,d.allow_output,d.allow_query,d.allow_write
            FROM gooci_console.tr_ai_exchange_task t
            JOIN gooci_console.tr_ai_skill_use u USING(enterprise_id,user_id,task_id)
            JOIN gooci_console.available_ai_skills(?,?) a ON a.revision_id=u.revision_id
            JOIN gooci_console.tr_ai_skill_review d ON d.revision_id=a.revision_id AND d.skill_id=a.skill_id
            WHERE t.task_id=? AND t.enterprise_id=? AND t.user_id=? AND t.deployment_id=? AND t.session_id=?
              AND u.revision_id=? AND u.revision_id=ANY(t.revisions) AND d.enterprise_id=t.enterprise_id AND d.approved
            """,(r,n)->new Grants(r.getBoolean(1),r.getBoolean(2),r.getBoolean(3),r.getBoolean(4)),
            o.tenant(),o.user(),s.task(),o.tenant(),o.user(),o.deployment(),o.session(),s.version());
        require(rows.size()==1,"审核版本或授权已变化");
        return rows.getFirst();
    }

    void dataEnabled() {
        require(!db.queryForList("SELECT 1 FROM gooci_console.tm_ai_skill_builtin WHERE code='gooci-data' AND enabled FOR SHARE").isEmpty(),
                "业务能力已停用");
    }

    @Transactional
    public void finish(Scope s) {
        Owner o=s.owner();
        require(s.task()!=null,"缺少任务");
        if(db.update("""
            UPDATE gooci_console.tr_ai_exchange_task SET closed_at=clock_timestamp()
            WHERE task_id=? AND deployment_id=? AND enterprise_id=? AND user_id=? AND session_id=? AND closed_at IS NULL
            """,s.task(),o.deployment(),o.tenant(),o.user(),o.session())==1) {
            db.update("DELETE FROM gooci_console.tr_ai_exchange_file WHERE task_id=? AND kind='input'",s.task());
            audit(s,"gateway","finish",null,null,"ok");
        }
    }

    void audit(Scope s,String channel,String action,UUID object,String operation,String outcome) {
        Owner o=s.owner();
        db.update("""
            INSERT INTO gooci_console.tr_ai_exchange_audit(deployment_id,enterprise_id,user_id,session_id,
                task_id,revision_id,channel,action,object_id,operation,outcome) VALUES(?,?,?,?,?,?,?,?,?,?,?)
            """,o.deployment(),o.tenant(),o.user(),o.session(),s.task(),s.version(),channel,action,object,operation,outcome);
    }
}
