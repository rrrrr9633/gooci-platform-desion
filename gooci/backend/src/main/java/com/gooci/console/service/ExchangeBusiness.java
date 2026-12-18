package com.gooci.console.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gooci.console.common.BusinessException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.gooci.console.service.ExchangeCodec.*;
import static com.gooci.console.service.SkillLibrary.require;

/** Console adapters. No implicit LoginUserHolder, arbitrary field selection or service impersonation. */
@Service
final class ExchangeBusiness {
    private final JdbcTemplate db;
    private final RegisteredActions actions;
    ExchangeBusiness(JdbcTemplate db, RegisteredActions actions) {
        this.db = db;
        this.actions = actions;
    }
    private static final String DENIED="目标不存在或无操作权限";

    Object query(ToolAccess.Actor a,String op,JsonNode params,String deployment,boolean write) {
        fields(params,"limit");
        JsonNode limit=params.path("limit");
        int count=limit.isMissingNode()?10:limit.isInt()?limit.intValue():0;
        require(count>=1 && count<=50,"limit 必须在 1 至 50 之间");
        var items=switch(op) {
            case "app.actions" -> actions.list(a, deployment, write, count);
            case "todo.pending" -> db.queryForList("""
                SELECT id,app_code AS "appCode",task_type AS "taskType",content,crt_time AS "createdAt"
                FROM gooci_console.tm_todo WHERE ts_enter_id=? AND tm_sys_user_id=? AND is_delete='0'
                AND status_flag='0' ORDER BY crt_time DESC NULLS LAST,id LIMIT ?
                """,a.enterprise(),a.userId(),count);
            case "inbox.unread" -> db.queryForList("""
                SELECT id,app_code AS "appCode",content,send_time AS "sentAt"
                FROM gooci_console.tm_inbox WHERE ts_enter_id=? AND tm_sys_user_id=? AND is_delete='0'
                AND read_flag='0' ORDER BY send_time DESC NULLS LAST,id LIMIT ?
                """,a.enterprise(),a.userId(),count);
            case "device.list" -> {
                require(a.admin(),DENIED);
                yield db.queryForList("""
                    SELECT id,device_code AS code,device_alias AS alias,device_status AS status
                    FROM gooci_console.tm_device WHERE ts_enter_id=? AND is_delete='0' ORDER BY device_code,id LIMIT ?
                    """,a.enterprise(),count);
            }
            default -> throw new BusinessException("不支持的查询");
        };
        return Map.of("items",items);
    }

    record Change(String id,String version,JsonNode before,JsonNode after) {}
    Change plan(ToolAccess.Actor a,String op,JsonNode params) {
        String id=text(params,"id");
        require(id.matches("[a-zA-Z0-9_-]{1,36}"),"目标标识无效");
        String key,value;
        switch(op) {
            case "inbox.markRead" -> {
                fields(params,"id");
                key="readFlag"; value="1";
            }
            case "device.rename" -> {
                require(a.admin(),DENIED);
                fields(params,"id","alias");
                key="alias"; value=text(params,key).strip();
                require(value.matches("[\\p{L}\\p{N}_() （）-]{1,80}"),"设备别名无效");
            }
            default -> throw new BusinessException("不支持的变更");
        }
        var snapshot=current(a,op,id);
        ObjectNode after=snapshot.before().deepCopy();
        require(!value.equals(after.path(key).textValue()),"无需变更");
        after.put(key,value);
        return new Change(id,snapshot.version(),snapshot.before(),after);
    }

    // Lock and check the actual domain row, not only a proposal. xmin catches ABA and
    // changes within one second even though the console timestamps have second precision.
    private Change current(ToolAccess.Actor a,String op,String id) {
        List<Change> rows=switch(op) {
            case "inbox.markRead" -> db.query("""
                SELECT xmin::text,jsonb_build_object('id',id,'content',content,'readFlag',read_flag)::text
                FROM gooci_console.tm_inbox WHERE ts_enter_id=? AND tm_sys_user_id=? AND id=? AND is_delete='0'
                FOR UPDATE
                """,(r,n)->new Change(id,r.getString(1),parse(r.getString(2)),null),a.enterprise(),a.userId(),id);
            case "device.rename" -> {
                require(a.admin(),DENIED);
                yield db.query("""
                    SELECT xmin::text,jsonb_build_object('id',id,'code',device_code,'alias',device_alias)::text
                    FROM gooci_console.tm_device WHERE ts_enter_id=? AND id=? AND is_delete='0' FOR UPDATE
                    """,(r,n)->new Change(id,r.getString(1),parse(r.getString(2)),null),a.enterprise(),id);
            }
            default -> throw new BusinessException(DENIED);
        };
        require(rows.size()==1,DENIED);
        return rows.getFirst();
    }

    void apply(ToolAccess.Actor a,String op,Change c) {
        var params=com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("id",c.id());
        if(op.equals("device.rename")) params.put("alias",text(c.after(),"alias"));
        require(plan(a,op,params).equals(c),"数据已改变，请重新提案");
        int changes=switch(op) {
            case "inbox.markRead" -> db.update("""
                UPDATE gooci_console.tm_inbox SET read_flag='1',upd_usr_id=?,upd_time=clock_timestamp(),
                  upd_usr_name=(SELECT display_name FROM gooci_console.tm_sys_user WHERE id=? AND ts_enter_id=?)
                WHERE ts_enter_id=? AND tm_sys_user_id=? AND id=? AND is_delete='0' AND read_flag='0' AND xmin::text=?
                """,a.userId(),a.userId(),a.enterprise(),a.enterprise(),a.userId(),c.id(),c.version());
            case "device.rename" -> db.update("""
                UPDATE gooci_console.tm_device SET device_alias=?,upd_usr_id=?,upd_time=clock_timestamp(),
                  upd_usr_name=(SELECT display_name FROM gooci_console.tm_sys_user WHERE id=? AND ts_enter_id=?)
                WHERE ts_enter_id=? AND id=? AND is_delete='0' AND xmin::text=?
                """,text(c.after(),"alias"),a.userId(),a.userId(),a.enterprise(),a.enterprise(),c.id(),c.version());
            default -> throw new BusinessException(DENIED);
        };
        require(changes==1 && current(a,op,c.id()).before().equals(c.after()),"变更校验失败");
    }
}
