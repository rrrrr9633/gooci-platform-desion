package com.gooci.console.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.gooci.console.common.BusinessException;
import com.gooci.console.service.ExchangeGuard.Scope;
import com.gooci.console.service.ToolAccess.Actor;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.gooci.console.service.ExchangeCodec.*;
import static com.gooci.console.service.SkillLibrary.require;
import static java.nio.charset.StandardCharsets.UTF_8;

@Service
final class RegisteredActions {
    private final JdbcTemplate db;
    private final ToolAccess access;
    private final JsonNode contracts;
    static final String WRITE="app.propose", READ="app.query", DENY="应用权限或接口版本已变化";
    private final ActionTransport transport;
    RegisteredActions(JdbcTemplate db, ToolAccess access,ActionTransport transport) {
        this.transport=transport;
        this.db=db;
        this.access=access;
        String raw=System.getenv("GOOCI_ACTION_CONTRACTS");
        contracts=parse(raw==null || raw.isBlank()?"[]":raw);
    }

    record Row(String app,String code,String type,String method,String path,String permission,String version,
               int revision,String origin,String target,String data,String versions) {}
    record Call(Row row,ActionContract contract,List<String> roles,JsonNode args) {
        String label() { return row.app()+":"+row.code()+":"+row.version()+":"+row.revision(); }
        ExchangeBusiness.Change plan() {
            String id=row.app()+":"+row.code()+":"+hash(json(args).getBytes(UTF_8));
            var after=parse(json(Map.of("appCode",row.app(),"actionCode",row.code(),"appVersion",row.version(),
                    "revision",row.revision(),"method",row.method(),"args",args)));
            return new ExchangeBusiness.Change(id, hash(json(List.of(row,contract.fingerprint,roles)).getBytes(UTF_8)),
                    parse("{}"),after);
        }
    }

    private List<Row> rows(Actor a,String deployment,boolean write,String app,String code,int count) {
        String[] usable=access.tools(a).stream().filter(t->t.usable(a) && t.entryPath()!=null && !t.entryPath().isBlank())
                .map(ToolAccess.Tool::appCode).distinct().toArray(String[]::new);
        if(usable.length==0) return List.of();
        return db.query("""
            SELECT a.app_code,a.action_code,a.action_type,a.http_method,a.relative_path,a.permission,c.version_text,
                   a.revision,d.public_origin,o.target_url,g.data_role_name,
                   concat_ws(':',a.xmin,c.xmin,d.xmin,o.xmin,g.xmin)
            FROM gooci_console.tm_app_ai_action a
            JOIN gooci_console.tm_cloud_deployment d ON d.ts_enter_id=a.ts_enter_id AND d.deployment_id=?
            JOIN gooci_console.tm_app_catalog c ON c.app_code=a.app_code AND c.is_delete='0'
              AND c.status_flag IN ('listed','gray') AND (c.app_kind='CORE' OR (c.app_kind='TENANT' AND c.ts_enter_id=a.ts_enter_id))
            JOIN gooci_console.tm_app_open o ON o.ts_enter_id=a.ts_enter_id AND o.app_code=a.app_code
              AND o.is_delete='0' AND o.hide_flag='0' AND nullif(trim(o.entry_path),'') IS NOT NULL
            JOIN gooci_console.tr_user_app_grant g ON g.ts_enter_id=a.ts_enter_id AND g.app_code=a.app_code
              AND g.tm_sys_user_id=? AND g.is_delete='0'
            WHERE a.ts_enter_id=? AND a.enabled AND a.app_code=ANY(CAST(? AS varchar[]))
              AND (a.action_type='query' OR (a.action_type='propose' AND ?))
              AND ((a.permission='ADMIN' AND ?) OR (a.permission LIKE 'FUNC:%' AND
                  substring(a.permission from 6)=ANY(string_to_array(g.func_role_name,'、'))))
              AND a.app_code=coalesce(?,a.app_code) AND a.action_code=coalesce(?,a.action_code)
            ORDER BY a.app_code,a.action_code LIMIT ? FOR SHARE OF a,c,d,o,g
            """,(r,n)->new Row(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
                r.getString(6),r.getString(7),r.getInt(8),r.getString(9),r.getString(10),r.getString(11),r.getString(12)),
                deployment,a.userId(),a.enterprise(),usable,write,a.admin(),app,code,count);
    }

    private Call bind(Actor a,String deployment,Row r,JsonNode args) {
        var c=new ActionContract(contracts,r,a.enterprise(),deployment);
        require(transport.allowed(c) && r.data()!=null && !r.data().isBlank(),DENY);
        String[] names=r.data().split("、",-1);
        require(names.length<=16 && Arrays.stream(names).noneMatch(String::isBlank),DENY);
        var live=db.queryForList("""
            SELECT role_kind||':'||role_name||':'||xmin::text FROM gooci_console.tm_app_role
            WHERE ts_enter_id=? AND app_code=? AND is_delete='0' AND
              ((role_kind='DATA' AND role_name=ANY(CAST(? AS varchar[]))) OR
               (role_kind='FUNC' AND 'FUNC:'||role_name=?)) ORDER BY role_kind,role_name FOR SHARE
            """,String.class,a.enterprise(),r.app(),names,r.permission());
        require(live.size()==names.length+(r.permission().equals("ADMIN")?0:1),DENY);
        Row pinned=new Row(r.app(),r.code(),r.type(),r.method(),r.path(),r.permission(),r.version(),r.revision(),
                r.origin(),r.target(),r.data(),r.versions()+json(live));
        return new Call(pinned,c,List.of(names),args==null?null:c.params(args));
    }

    List<Map<String,Object>> list(Actor a,String deployment,boolean write,int count) {
        var result=new ArrayList<Map<String,Object>>();
        for(Row r:rows(a,deployment,write,null,null,count)) {
            try {
                Call call=bind(a,deployment,r,null);
                result.add(Map.of("appCode",r.app(),"actionCode",r.code(),"actionType",r.type(),"method",r.method(),
                    "revision",r.revision(),"appVersion",r.version(),"input",call.contract().input(),"executable",true));
            } catch(BusinessException | IllegalArgumentException denied) {
                result.add(Map.of("appCode",r.app(),"actionCode",r.code(),"actionType",r.type(),"executable",false));
            }
        }
        return result;
    }

    Call resolve(Scope s,Actor a,JsonNode p,boolean write) {
        fields(p,"appCode","actionCode","appVersion","revision","method","args");
        var found=rows(a,s.owner().deployment(),write,text(p,"appCode"),text(p,"actionCode"),1);
        require(found.size()==1 && p.has("args"),DENY);
        Row r=found.getFirst();
        require(r.type().equals(write?"propose":"query") && text(p,"appVersion").equals(r.version())
                && text(p,"method").equals(r.method()) && p.path("revision").isInt() && p.get("revision").intValue()==r.revision(),DENY);
        JsonNode args=p.get("args");
        if(args.isTextual()) {
            require(args.textValue().getBytes(UTF_8).length<=2048,DENY);
            args=parse(args.textValue());
        }
        try {return bind(a,s.owner().deployment(),r,args);}
        catch(IllegalArgumentException ex) {throw new BusinessException(DENY);}
    }
}
