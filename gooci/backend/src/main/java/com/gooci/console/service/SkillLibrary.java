package com.gooci.console.service;

import com.gooci.console.common.BusinessException;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipInputStream;

/** Packages are immutable data. Never extract or execute user files on the application host. */
@Service
public class SkillLibrary {
    public static final String SYSTEM = "@system";
    private final JdbcTemplate db;
    public SkillLibrary(JdbcTemplate db) { this.db = db; }
    public record Draft(UUID skill, String name, String text, String archive, UUID draftId, String trigger) {}
    public UUID saveDraft(String tenant,String user,Draft d) {
        require(d != null && !SYSTEM.equals(tenant),"无法保存");
        UUID id = d.draftId()==null ? UUID.randomUUID() : d.draftId();
        db.update("""
            INSERT INTO gooci_console.tm_ai_skill_draft(enterprise_id,user_id,draft_id,skill_id,name,instructions,archive)
            VALUES(?,?,?,?,?,?,?) ON CONFLICT(enterprise_id,user_id,draft_id) DO UPDATE SET
            skill_id=excluded.skill_id,name=excluded.name,instructions=excluded.instructions,archive=excluded.archive,saved_at=now()
            """, tenant,user,id,d.skill(),Objects.toString(d.name(),""),Objects.toString(d.text(),""),Objects.toString(d.archive(),""));
        return id;
    }
    public void removeDraft(String tenant,String user,UUID id) {
        db.update("DELETE FROM gooci_console.tm_ai_skill_draft WHERE enterprise_id=? AND user_id=? AND draft_id=?",tenant,user,id);
    }
    public List<Map<String,Object>> drafts(String tenant,String user) {
        return db.queryForList("SELECT draft_id,skill_id,name,saved_at FROM gooci_console.tm_ai_skill_draft WHERE enterprise_id=? AND user_id=? ORDER BY saved_at DESC",tenant,user);
    }
    public Map<String,Object> draft(String tenant,String user,UUID id) {
        return db.queryForMap("SELECT draft_id,skill_id,name,instructions,archive FROM gooci_console.tm_ai_skill_draft WHERE enterprise_id=? AND user_id=? AND draft_id=?",tenant,user,id);
    }
    public record Policy(String audience, List<String> users, List<String> disabled, boolean enabled, UUID revision) {}
    public record Sandbox(boolean python, boolean javascript, boolean attachments, boolean output,
                          boolean network, boolean query, boolean write, int memory, int seconds) {}
    public record Decision(boolean approve, String reason, Sandbox sandbox) {
        public Decision(boolean approve, String reason) { this(approve,reason,null); }
    }
    public record FileView(String path, String content) {}
    public record PackageView(String instructions, List<FileView> files) {}

    public static void require(boolean value, String message) {
        if (!value) throw new BusinessException(message);
    }
    public void scope(String tenant) {
        require(SYSTEM.equals(tenant) || !db.queryForList("SELECT id FROM gooci_console.tm_enter WHERE id=? AND is_delete='0'", tenant).isEmpty(), "企业不存在");
    }
    static PackageView unpack(byte[] bytes) {
        String main = null;
        var files = new ArrayList<FileView>();
        var names = new HashSet<String>();
        int total = 0;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String path = entry.getName();
                require(names.size() < 100 && path.length() <= 240 && !path.startsWith("/") && !path.contains("\\")
                        && !path.contains(":") && !path.matches("(?s).*\\p{Cntrl}.*") && !Arrays.asList(path.split("/")).contains("..")
                        && names.add(path.toLowerCase(Locale.ROOT)), "压缩包文件过多、重名或路径无效");
                byte[] data = zip.readNBytes(524289);
                total += data.length;
                require(data.length <= 524288 && total <= 2097152, "单文件上限 512 KiB，解压总上限 2 MiB");
                if (entry.isDirectory()) continue;
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
                require(!text.contains("\0"), "仅支持 UTF-8 文本资源和脚本");
                if (path.matches("(?:[^/]+/)?SKILL\\.md")) {
                    require(main == null, "只能包含一个 SKILL.md");
                    main = text;
                } else files.add(new FileView(path, text));
            }
        } catch (IOException | IllegalArgumentException ex) { throw new BusinessException("ZIP 或 UTF-8 格式无效"); }
        require(main != null, "ZIP 根目录或一级目录需要 SKILL.md");
        return new PackageView(main, files);
    }
    public PackageView view(String tenant, UUID revision) {
        var rows = db.query("SELECT instructions,package_bytes FROM gooci_console.tm_ai_skill_revision WHERE enterprise_id=? AND revision_id=?",
                (rs,i) -> rs.getBytes(2) == null ? new PackageView(rs.getString(1), List.of()) : unpack(rs.getBytes(2)), tenant, revision);
        require(rows.size() == 1, "版本不存在");
        return rows.get(0);
    }
    @Transactional
    public UUID submit(String tenant, String user, Draft draft, boolean ops) {
        scope(tenant);
        require(draft != null && (ops || !SYSTEM.equals(tenant)), "无法提交");
        byte[] bytes = null;
        String text = draft.text();
        if (draft.archive() != null && !draft.archive().isBlank()) {
            require(draft.archive().length() <= 960000, "ZIP 不能超过 700 KiB");
            bytes = Base64.getDecoder().decode(draft.archive());
            require(bytes.length <= 716800, "ZIP 不能超过 700 KiB");
            text = unpack(bytes).instructions();
        }
        require(text != null && !text.isBlank() && !text.contains("\0") && text.getBytes(StandardCharsets.UTF_8).length <= 131072, "正文不能为空或超过 128 KiB");
        UUID id = draft.skill();
        if (id == null) {
            require(draft.name()!=null && !draft.name().isBlank() && draft.name().length() <= 100, "请填写智能体名称");
            id = db.queryForObject("INSERT INTO gooci_console.tm_ai_skill(enterprise_id,name) VALUES (?,?) RETURNING skill_id", UUID.class, tenant, draft.name().strip());
        } else {
            lock(tenant, id);
            if (!ops) require(Boolean.TRUE.equals(db.queryForObject("""
                SELECT bool_and(source='EMPLOYEE' AND submitted_by=?) FROM gooci_console.tm_ai_skill_revision
                 WHERE enterprise_id=? AND skill_id=?
                """, Boolean.class, user, tenant, id)), "只能修改自己的提交");
            require(db.queryForList("""
                SELECT 1 FROM gooci_console.tm_ai_skill_revision r LEFT JOIN gooci_console.tr_ai_skill_review d USING(revision_id)
                WHERE r.skill_id=? AND d.revision_id IS NULL
                """, id).isEmpty(), "已有版本等待审核");
        }
        if (!ops && draft.draftId()!=null) removeDraft(tenant,user,draft.draftId());
        String trigger = SYSTEM.equals(tenant) ? draft.trigger() : "manual";
        require(trigger != null && Set.of("frontend","project","always","manual").contains(trigger),"请选择触发条件");
        return db.queryForObject("""
            INSERT INTO gooci_console.tm_ai_skill_revision(enterprise_id,skill_id,submitted_by,source,instructions,package_bytes,trigger_kind)
            VALUES (?,?,?,?,?,?,?) RETURNING revision_id
            """, UUID.class, tenant, id, user, ops ? "OPS" : "EMPLOYEE", text, bytes,trigger);
    }
    @Transactional
    public void review(String tenant, UUID id, UUID revision, String reviewer, Decision d) {
        lock(tenant,id);
        String reason = Objects.toString(d.reason(), "").strip();
        require((d.approve() || !reason.isEmpty()) && reason.length() <= 1000, "驳回需要原因，最多 1000 字");
        Sandbox p = d.approve() ? d.sandbox() : null;
        if (p == null) p = new Sandbox(false,false,false,false,false,false,false,512,60);
        require(!p.network(),"禁止沙箱联网");
        require(!p.write() || p.query(),"写入提案需同时授权查询以展示变更前后");
        require(!SYSTEM.equals(tenant) || !(p.attachments() || p.output() || p.query() || p.write()),
                "系统默认智能体不能访问员工文件或业务数据");
        int memory = p.memory()==0 && !p.python() && !p.javascript() ? 512 : p.memory();
        int seconds = p.seconds()==0 && !p.python() && !p.javascript() ? 60 : p.seconds();
        require(memory>=128 && memory<=512 && seconds>0 && seconds<=60,"超出沙箱上限");
        if (p.python() || p.javascript()) {
            require(!SYSTEM.equals(tenant) && p.python()!=p.javascript(),"请选择一个租户脚本入口");
            byte[] zip = db.queryForObject("SELECT package_bytes FROM gooci_console.tm_ai_skill_revision WHERE enterprise_id=? AND skill_id=? AND revision_id=?",byte[].class,tenant,id,revision);
            String entry = p.python()?"scripts/main.py":"scripts/main.js";
            require(zip!=null && unpack(zip).files().stream().filter(f->entry.equals(f.path())).count()==1,"缺少唯一入口 "+entry);
        }
        // The runtime role only has INSERT on immutable decisions.
        require(db.update("""
            INSERT INTO gooci_console.tr_ai_skill_review(enterprise_id,skill_id,revision_id,reviewer,approved,reason,
                run_python,run_js,allow_input,allow_output,allow_query,allow_write,memory_mb,timeout_s)
            SELECT enterprise_id,skill_id,revision_id,?,?,?,?,?,?,?,?,?,?,? FROM gooci_console.tm_ai_skill_revision
            WHERE enterprise_id=? AND skill_id=? AND revision_id=? ON CONFLICT DO NOTHING
            """,reviewer,d.approve(),reason,p.python(),p.javascript(),p.attachments(),p.output(),p.query(),p.write(),
                memory,seconds,tenant,id,revision)==1, "版本不存在或已审核，请刷新");
        // Never change the audience here. New skills are disabled, updates keep existing grants.
        if (d.approve()) db.update("UPDATE gooci_console.tm_ai_skill SET published_revision=? WHERE enterprise_id=? AND skill_id=?", revision,tenant,id);
    }

    @Transactional
    public void distribute(String tenant, UUID id, Policy p) {
        lock(tenant,id);
        require(p.revision()!=null && ("SELECTED".equals(p.audience()) || "ALL".equals(p.audience())), "请先审核并选择发布范围");
        require(db.update("""
            UPDATE gooci_console.tm_ai_skill SET audience=?,enabled=?
            WHERE enterprise_id=? AND skill_id=? AND published_revision=?
            """,p.audience(),p.enabled(),tenant,id,p.revision())==1,"版本已改变，请刷新");
        if (SYSTEM.equals(tenant)) return;
        var rules = new LinkedHashMap<String,Boolean>();
        if ("SELECTED".equals(p.audience())) for (String user : p.users()) rules.put(user,true);
        for (String user : p.disabled()) rules.put(user,false);
        db.update("DELETE FROM gooci_console.tr_ai_skill_employee WHERE enterprise_id=? AND skill_id=?", tenant,id);
        rules.forEach((user, allowed) -> require(db.update("""
            INSERT INTO gooci_console.tr_ai_skill_employee(enterprise_id,skill_id,user_id,allowed)
            SELECT ts_enter_id,?,id,? FROM gooci_console.tm_sys_user WHERE ts_enter_id=? AND id=? AND is_delete='0'
            """,id,allowed,tenant,user)==1,"员工不属于当前租户"));
    }

    public List<Map<String,Object>> versions(String tenant, String mine) {
        String condition = mine == null ? "" : " AND r.source='EMPLOYEE' AND r.submitted_by=?";
        return db.queryForList("""
            SELECT s.name, s.skill_id, r.revision_id, r.source,r.submitted_at,r.submitted_by,
                   s.enabled,s.audience,s.published_revision,d.approved,d.reason,d.reviewer,d.reviewed_at,
                   d.run_python,d.run_js,d.allow_input,d.allow_output,d.allow_query,d.allow_write,d.memory_mb,d.timeout_s,
                   row_number() OVER (PARTITION BY s.skill_id ORDER BY r.submitted_at) AS version,
                   r.package_bytes IS NOT NULL AS bundled, r.trigger_kind, u.display_name, u.staff_code,
                   (SELECT string_agg(dep.dept_name, '、') FROM gooci_console.tr_user_dept ud
                    JOIN gooci_console.tm_dept dep ON dep.id=ud.tm_dept_id AND dep.ts_enter_id=r.enterprise_id
                    WHERE ud.tm_sys_user_id=u.id AND ud.ts_enter_id=r.enterprise_id AND dep.is_delete='0') AS department
            FROM gooci_console.tm_ai_skill_revision r JOIN gooci_console.tm_ai_skill s USING(enterprise_id,skill_id)
            LEFT JOIN gooci_console.tr_ai_skill_review d USING(revision_id)
            LEFT JOIN gooci_console.tm_sys_user u ON r.source='EMPLOYEE' AND u.id=r.submitted_by AND u.ts_enter_id=r.enterprise_id
            WHERE r.enterprise_id=?
            """ + condition + " ORDER BY r.submitted_at DESC", mine == null ? new Object[]{tenant} : new Object[]{tenant,mine});
    }
    public List<Map<String,Object>> available(String tenant, String user) {
        return db.queryForList("""
            SELECT a.*, (SELECT count(*) FROM gooci_console.tm_ai_skill_revision r
              WHERE r.skill_id=a.skill_id AND r.enterprise_id=? AND r.submitted_at <= current_rev.submitted_at) AS version
            FROM gooci_console.available_ai_skills(?,?) a
            JOIN gooci_console.tm_ai_skill_revision current_rev ON current_rev.revision_id=a.revision_id
            ORDER BY a.name,a.skill_id
            """, tenant,tenant,user);
    }
    public record Editable(String instructions, byte[] archive) {}
    public Editable own(String tenant,String user,UUID revision) {
        var rows=db.query("""
            SELECT instructions,package_bytes FROM gooci_console.tm_ai_skill_revision
            WHERE enterprise_id=? AND revision_id=? AND source='EMPLOYEE' AND submitted_by=?
            """, (rs,i) -> new Editable(rs.getString(1),rs.getBytes(2)), tenant,revision,user);
        require(rows.size()==1, "无权查看此版本");
        return rows.get(0);
    }
    private void lock(String tenant, UUID id) {
        require(!db.queryForList("SELECT 1 FROM gooci_console.tm_ai_skill WHERE enterprise_id=? AND skill_id=? FOR UPDATE", tenant, id).isEmpty(), "智能体不存在");
    }
}
