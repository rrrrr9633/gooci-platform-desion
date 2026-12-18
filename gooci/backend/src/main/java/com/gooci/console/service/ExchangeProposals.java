package com.gooci.console.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.gooci.console.service.ExchangeGuard.*;
import com.gooci.console.service.ExchangeBusiness.Change;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.gooci.console.service.ExchangeCodec.*;
import static com.gooci.console.service.SkillLibrary.require;

/** Reads and terminal state transitions use stored scope and immutable diffs only. */
@Service
final class ExchangeProposals {
    private final JdbcTemplate db;
    private final ExchangeBusiness business;
    private final ExchangeGuard guard;
    ExchangeProposals(JdbcTemplate db, ExchangeBusiness business, ExchangeGuard guard) {
        this.db=db; this.business=business; this.guard=guard;
    }
    record Proposal(UUID id,UUID taskId,UUID versionId,String operation,String targetId,JsonNode before,
                    JsonNode after,String state,String expiresAt) {}
    private record Stored(Proposal view,String version) {}
    private static final String COLS="""
        p.id,p.task_id,p.revision_id,p.operation,p.target_id,p.before_state::text,p.after_state::text,
        p.state,p.expires_at,p.row_version
        """;
    private static final String OWNED="SELECT "+COLS+"""
        FROM gooci_console.tr_ai_exchange_proposal p
        JOIN gooci_console.tr_ai_exchange_task t USING(enterprise_id,user_id,task_id)
        WHERE t.deployment_id=? AND t.enterprise_id=? AND t.user_id=? AND t.session_id=?
        AND p.state='pending' AND p.expires_at>clock_timestamp()
        """;
    private static final org.springframework.jdbc.core.RowMapper<Stored> READ=(r,n)->new Stored(
            new Proposal(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
                r.getString(4),r.getString(5),parse(r.getString(6)),parse(r.getString(7)),r.getString(8),
                r.getTimestamp(9).toInstant().toString()),r.getString(10));

    Object propose(Scope s,ToolAccess.Actor actor,String op,JsonNode params) {
        Owner o=s.owner();
        Change c=business.plan(actor,op,params);
        require(db.queryForObject("""
            SELECT count(*) FROM gooci_console.tr_ai_exchange_proposal WHERE enterprise_id=? AND user_id=?
            AND state='pending' AND expires_at>clock_timestamp()
            """,Integer.class,o.tenant(),o.user())<32,"待确认提案过多");
        var rows=db.query("""
            INSERT INTO gooci_console.tr_ai_exchange_proposal AS p(enterprise_id,user_id,task_id,revision_id,
                operation,target_id,row_version,before_state,after_state)
            VALUES(?,?,?,?,?,?,?,CAST(? AS jsonb),CAST(? AS jsonb)) ON CONFLICT DO NOTHING RETURNING
            """+COLS,READ,o.tenant(),o.user(),s.task(),s.version(),op,c.id(),c.version(),json(c.before()),json(c.after()));
        require(rows.size()==1,"已有相同目标提案，禁止重复操作");
        var proposal=rows.getFirst().view();
        guard.audit(s,"model","propose",proposal.id(),op,"ok");
        return proposal;
    }
    Object pending(Owner o,ToolAccess.Actor actor) {
        guard.dataEnabled();
        var rows=db.query(OWNED+"""
            AND (p.operation='inbox.markRead' OR (p.operation='device.rename' AND ?))
            AND p.revision_id=ANY(t.revisions) AND EXISTS(
                SELECT 1 FROM gooci_console.available_ai_skills(?,?) a
                JOIN gooci_console.tr_ai_skill_review d ON d.revision_id=a.revision_id
                WHERE a.revision_id=p.revision_id AND d.enterprise_id=t.enterprise_id
                  AND d.approved AND d.allow_write AND d.allow_query)
            ORDER BY p.created_at DESC,p.id LIMIT 32
            """,READ,o.deployment(),o.tenant(),o.user(),o.session(),actor.admin(),o.tenant(),o.user());
        return Map.of("items",rows.stream().map(Stored::view).toList());
    }

    Object decide(Owner o,ToolAccess.Actor actor,UUID id,String action) {
        var rows=db.query(OWNED+" AND p.id=? FOR UPDATE OF p",READ,o.deployment(),o.tenant(),o.user(),o.session(),id);
        require(rows.size()==1,"提案无效、已处理或已过期");
        var row=rows.getFirst();
        Proposal p=row.view();
        Scope original=new Scope(o,p.taskId(),p.versionId());
        boolean confirm=action.equals("confirm");
        if(confirm) {
            var grants=guard.grants(original,true);
            require(grants.query() && grants.write(),"版本未授权业务写入");
            guard.dataEnabled();
            business.apply(actor,p.operation(),new Change(p.targetId(),row.version(),p.before(),p.after()));
            guard.member(o,false);
        }
        // Never disclose the saved diff on cancellation (allowed even after skill revocation).
        String state=confirm?"confirmed":"cancelled";
        require(db.update("""
            UPDATE gooci_console.tr_ai_exchange_proposal SET state=?,decided_at=clock_timestamp()
            WHERE id=? AND state='pending' AND expires_at>clock_timestamp()
            """,state,id)==1,"提案已失效");
        guard.audit(original,"user",action,id,p.operation(),"ok");
        return confirm?Map.of("id",id,"state",state,"operation",p.operation(),"before",p.before(),"after",p.after())
                :Map.of("id",id,"state",state);
    }
}
