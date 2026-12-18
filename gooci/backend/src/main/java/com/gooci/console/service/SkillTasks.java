package com.gooci.console.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.gooci.console.service.SkillLibrary.require;

@Service
public class SkillTasks {
    private final JdbcTemplate db;
    public SkillTasks(JdbcTemplate db) { this.db=db; }
    public record Selection(UUID task, List<UUID> selected, boolean frontend, boolean project,
                            List<UUID> defaults, List<String> builtins) {}
    public record Material(UUID revision, String name, String text) {}
    public record Result(List<UUID> defaults, List<String> builtins, List<Material> materials) {}

    @Transactional
    public Result resolve(String tenant,String user,Selection s) {
        require(s!=null && s.task()!=null && s.selected()!=null && s.selected().size()<=8,"每次最多选择 8 个智能体");
        var requested = new LinkedHashSet<>(s.selected());
        require(!requested.contains(null) && requested.size()==s.selected().size(),"版本无效");
        // A task pins both its manual and its automatic selections; no replacement mid-task.
        var defaults = db.queryForList("""
            SELECT r.revision_id FROM gooci_console.tm_ai_skill k
            JOIN gooci_console.tm_ai_skill_revision r ON r.revision_id=k.published_revision
            WHERE k.enterprise_id='@system' AND k.enabled AND
            (r.trigger_kind='always' OR (r.trigger_kind='project' AND ?) OR (r.trigger_kind='frontend' AND ?))
            ORDER BY k.skill_id
            """,UUID.class,s.project(),s.frontend());
        var builtin = db.queryForList("""
            SELECT code FROM gooci_console.tm_ai_skill_builtin WHERE enabled AND
            ((code='taste-skill' AND ?) OR (code='gooci-data' AND ?)) ORDER BY code
            """,String.class,s.frontend(),s.project());
        if (s.defaults()!=null || s.builtins()!=null) {
            require(s.defaults()!=null && s.builtins()!=null && defaults.containsAll(s.defaults()) && builtin.containsAll(s.builtins()),"默认智能体已变更，请重新发送");
            defaults=s.defaults(); builtin=s.builtins();
        }
        var contents=new ArrayList<Material>();
        int size=0;
        var ids=new ArrayList<>(defaults);
        ids.addAll(requested);
        for (UUID id:ids) {
            var matching=db.query("""
                SELECT r.revision_id,k.name,r.instructions FROM gooci_console.tm_ai_skill k
                JOIN gooci_console.tm_ai_skill_revision r ON k.published_revision=r.revision_id
                WHERE r.revision_id=? AND k.enabled AND k.enterprise_id=? AND
                (k.enterprise_id='@system' OR EXISTS (SELECT 1 FROM gooci_console.available_ai_skills(?,?) a
                   WHERE a.revision_id=r.revision_id))
                """,(rs,i)->new Material(id,rs.getString(2),rs.getString(3)),id,
                    requested.contains(id)?tenant:SkillLibrary.SYSTEM,tenant,user);
            require(matching.size()==1,"智能体版本已更新或权限已变更，请重新选择");
            var item=matching.get(0);
            size+=item.text().length();
            require(size<=131072,"本次智能体内容过长，请减少选择");
            contents.add(item);
            db.update("""
                INSERT INTO gooci_console.tr_ai_skill_use(enterprise_id,user_id,task_id,revision_id)
                VALUES(?,?,?,?) ON CONFLICT DO NOTHING
                """,tenant,user,s.task(),id);
        }
        return new Result(defaults,builtin,contents);
    }
}
