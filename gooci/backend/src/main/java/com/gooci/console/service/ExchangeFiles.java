package com.gooci.console.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.gooci.console.service.ExchangeGuard.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.gooci.console.service.ExchangeCodec.*;
import static com.gooci.console.service.SkillLibrary.require;

/** Call under an exchange transaction. The employee lock serializes cross-task quota checks. */
@Service
final class ExchangeFiles {
    private final JdbcTemplate db;
    private final ExchangeGuard guard;
    ExchangeFiles(JdbcTemplate db, ExchangeGuard guard) { this.db=db; this.guard=guard; }

    UUID store(Scope s, JsonNode file, boolean input, String channel) {
        // Only employee uploads can opt in. Keep the shared decoder strict for all other channels.
        boolean modelReadable=false;
        if(input && "user".equals(channel) && file.has("modelReadable")) {
            var upload=(com.fasterxml.jackson.databind.node.ObjectNode)file.deepCopy();
            JsonNode consent=upload.remove("modelReadable");
            require(consent.isBoolean(),"模型读取授权必须为布尔值");
            modelReadable=consent.booleanValue();
            file=upload;
        }
        Blob b=decode(file);
        var o=s.owner();
        String kind=input?"input":"artifact";
        require(Boolean.TRUE.equals(db.queryForObject("""
            SELECT count(*)<256 AND coalesce(sum(octet_length(body)),0)+?<=33554432
              AND count(*) FILTER (WHERE task_id=? AND kind=?)<4
            FROM gooci_console.tr_ai_exchange_file WHERE enterprise_id=? AND user_id=? AND expires_at>clock_timestamp()
            """,Boolean.class,b.bytes().length,s.task(),kind,o.tenant(),o.user())),"文件数量或空间已达上限");
        var id=db.queryForObject("""
            INSERT INTO gooci_console.tr_ai_exchange_file(enterprise_id,user_id,task_id,revision_id,kind,name,mime,body,sha256,model_readable,expires_at)
            SELECT enterprise_id,user_id,task_id,?,?,?,?,?,?,?,CASE WHEN ? THEN expires_at ELSE clock_timestamp()+interval '30 days' END
            FROM gooci_console.tr_ai_exchange_task WHERE task_id=? AND closed_at IS NULL AND expires_at>clock_timestamp()
            RETURNING id
            """,UUID.class,s.version(),kind,b.name(),b.mime(),b.bytes(),b.sha(),modelReadable,input,s.task());
        guard.audit(s,channel,input?"attach":"publish",id,modelReadable?"model_consent":null,"ok");
        return id;
    }

    Map<String,Object> attach(Scope s,JsonNode p) {
        fields(p,"files");
        JsonNode files=p.path("files");
        require(files.isArray() && files.size()>0 && files.size()<=4,"一次接受 1 到 4 个附件");
        var ids=new ArrayList<UUID>();
        for(var f:files) ids.add(store(s,f,true,"user"));
        return Map.of("ids",ids);
    }

    private static final String META="""
        SELECT f.id,f.task_id AS "taskId",f.revision_id AS "versionId",f.name,f.mime,
               octet_length(f.body) AS size,f.sha256,f.created_at AS "createdAt",f.expires_at AS "expiresAt"
        FROM gooci_console.tr_ai_exchange_file f
        """;
    private static final String INPUTS="""
        WHERE f.task_id=? AND f.revision_id=? AND f.enterprise_id=? AND f.user_id=?
          AND f.kind='input' AND f.expires_at>clock_timestamp()
        """;
    private static final String INPUT_ORDER=" ORDER BY f.created_at,f.id LIMIT 4";
    private static final int MODEL_FILE_BYTES=4096; // At most 4 files per task, hence 16 KiB total.

    // SkillExchange holds the live task lock and checks grants(s,true).input() for this hand-picked version.
    Object inputs(Scope s) {
        Object[] scope={s.task(),s.version(),s.owner().tenant(),s.owner().user()};
        var items=db.queryForList(META+INPUTS+INPUT_ORDER,scope);
        if(!items.isEmpty()) {
            // Never project raw bytes into a result map, even temporarily. Script-only rows stay metadata-only.
            var byId=new HashMap<Object,Map<String,Object>>();
            for(var item:items) byId.put(item.get("id"),item);
            for(var file:db.query(DATA+INPUTS+" AND f.model_readable"+INPUT_ORDER,READ,scope)) {
                var item=byId.get(file.id());
                require(item!=null,"附件不可用");
                file.verify();
                byte[] bytes=file.bytes();
                int end=Math.min(bytes.length,MODEL_FILE_BYTES);
                // check() validated the full UTF-8 stream. Never split a multi-byte character.
                while(end<bytes.length && (bytes[end]&0xc0)==0x80) end--;
                item.put("text",new String(bytes,0,end,java.nio.charset.StandardCharsets.UTF_8));
                item.put("truncated",end<bytes.length);
                guard.audit(s,"model","read",file.id(),null,"ok");
            }
        }
        return Map.of("items",items);
    }
    private static final String HISTORY="""
        JOIN gooci_console.tr_ai_exchange_task t USING(enterprise_id,user_id,task_id)
        JOIN gooci_console.available_ai_skills(?,?) a ON a.revision_id=f.revision_id
        JOIN gooci_console.tr_ai_skill_review d ON d.revision_id=f.revision_id AND d.enterprise_id=f.enterprise_id
        WHERE t.deployment_id=? AND t.enterprise_id=? AND t.user_id=? AND t.session_id=? AND d.approved AND d.allow_output
          AND f.kind='artifact' AND f.expires_at>clock_timestamp() AND f.revision_id=ANY(t.revisions)
        """;
    Object artifacts(Owner o) {
        return Map.of("items",db.queryForList(META+HISTORY+" ORDER BY f.created_at DESC,f.id LIMIT 256",
                o.tenant(),o.user(),o.deployment(),o.tenant(),o.user(),o.session()));
    }
    private record Saved(UUID task, UUID version, UUID id, String name, String mime, byte[] bytes, String sha) {
        void verify() {
            Blob b=check(name,bytes);
            require(sha.equals(b.sha()) && mime.equals(b.mime()),"文件校验失败");
        }
        Map<String,String> verified(boolean preview) {
            verify();
            return Map.of("name",name,"mime",preview?"text/plain":mime,"base64",Base64.getEncoder().encodeToString(bytes));
        }
    }
    private static final String DATA="SELECT f.task_id,f.revision_id,f.id,f.name,f.mime,f.body,f.sha256 FROM gooci_console.tr_ai_exchange_file f ";
    private static final org.springframework.jdbc.core.RowMapper<Saved> READ=(r,i)->new Saved(r.getObject(1,UUID.class),
        r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getString(4),r.getString(5),r.getBytes(6),r.getString(7));
    Object fetch(Owner o,UUID id,String action) {
        var rows=db.query(DATA+HISTORY+" AND f.id=?",READ,o.tenant(),o.user(),o.deployment(),o.tenant(),o.user(),o.session(),id);
        require(rows.size()==1,"成果不可用");
        Saved f=rows.getFirst();
        Scope s=new Scope(o,f.task(),f.version());
        require(guard.grants(s,true).output(),"成果权限已变更");
        guard.audit(s,"user",action,id,null,"ok");
        return f.verified(action.equals("preview"));
    }

    // The reviewed script still receives the full, verified files regardless of model consent.
    String stdin(Scope s,String input) {
        var rows=db.query(DATA+INPUTS+INPUT_ORDER,READ,s.task(),s.version(),s.owner().tenant(),s.owner().user());
        if(rows.isEmpty()) return input;
        var files=new ArrayList<Map<String,String>>();
        for(var row:rows) {
            files.add(row.verified(false));
            guard.audit(s,"sandbox","read",row.id(),null,"ok");
        }
        return json(Map.of("input",input,"files",files));
    }
}
