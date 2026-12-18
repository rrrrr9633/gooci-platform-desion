package com.yanwei.platform.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.platform.domain.PfActor;
import com.yanwei.platform.domain.PfRole;
import com.yanwei.platform.identity.CurrentActor;
import com.yanwei.platform.identity.HandoffTickets;
import com.yanwei.platform.mapper.PfActorMapper;
import com.yanwei.platform.mapper.PfRoleMapper;
import com.yanwei.platform.web.dto.ActorRolesReq;
import com.yanwei.platform.web.dto.ActorView;
import com.yanwei.platform.web.dto.RoleSaveReq;
import com.yanwei.platform.web.dto.RoleView;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * @ClassName ActorService
 * @Description 核谷器跳转票、记下人、配角色。不在延伟建登录号
 */
@Service
public class ActorService {

    private static final Set<String> ENTRY_SET = Set.of("draw", "order", "qc", "report", "delivery");

    private final PfActorMapper actorMapper;
    private final PfRoleMapper roleMapper;
    private final String secret;
    private final boolean requireHandoff;
    private final String instanceEnterId;

    public ActorService(
            PfActorMapper actorMapper,
            PfRoleMapper roleMapper,
            @Value("${app.launch-secret:}") String secret,
            @Value("${app.require-handoff:false}") boolean requireHandoff,
            @Value("${app.enter-id:${YANWEI_ENTER_ID:}}") String enterId,
            org.springframework.core.env.Environment deployment) {
        this.actorMapper = actorMapper;
        this.roleMapper = roleMapper;
        this.secret = secret == null ? "" : secret.trim();
        this.instanceEnterId = enterId.trim();
        if (deployment.matchesProfiles("postgresql") && instanceEnterId.isBlank()) {
            throw new IllegalStateException("Missing YANWEI_ENTER_ID for PostgreSQL");
        }
        if (!instanceEnterId.isEmpty() && this.secret.isBlank()) {
            throw new IllegalStateException("A bound instance requires YANWEI_LAUNCH_SECRET");
        }
        this.requireHandoff = requireHandoff || !instanceEnterId.isEmpty();
    }

    public void bindRequest(String token) {
        if (token == null || token.isBlank() || secret.isBlank()) {
            demoOrGate();
            return;
        }
        try {
            Map<String, Object> payload = HandoffTickets.parse(secret, token);
            if (!instanceEnterId.isEmpty() && !instanceEnterId.equals(str(payload.get("enterId")))) {
                throw new IllegalArgumentException("不属于当前企业");
            }
            PfActor row = adopt(payload);
            CurrentActor.bind(snapshotOf(row));
        } catch (IllegalArgumentException ex) {
            if (requireHandoff) throw ex;
            CurrentActor.bind(CurrentActor.DEMO);
        }
    }

    private void demoOrGate() {
        if (requireHandoff) throw new IllegalArgumentException("请从工作台进入");
        CurrentActor.bind(CurrentActor.DEMO);
    }

    public ActorView me() {
        return toView(CurrentActor.get());
    }

    public List<ActorView> listActors() {
        requireAdmin();
        List<PfActor> rows = actorMapper.selectList(new LambdaQueryWrapper<PfActor>()
                // PostgreSQL sorts NULL first for DESC; keep unseen actors last on both engines.
                .last("ORDER BY LAST_SEEN IS NULL, LAST_SEEN DESC"));
        List<ActorView> views = new ArrayList<>();
        for (PfActor row : rows) views.add(toView(snapshotOf(row), row));
        return views;
    }

    public List<RoleView> listRoles() {
        requireAdmin();
        List<PfRole> rows = roleMapper.selectList(new LambdaQueryWrapper<PfRole>().orderByAsc(PfRole::getSortNo));
        List<RoleView> views = new ArrayList<>();
        for (PfRole row : rows) views.add(toRole(row));
        return views;
    }

    @Transactional
    public ActorView saveRoles(Long id, ActorRolesReq req) {
        requireAdmin();
        PfActor row = actorMapper.selectById(id);
        if (row == null) throw new IllegalArgumentException("这个人还没从工作台进来");
        row.setRoleCodes(join(cleanRoles(req == null ? List.of() : req.getRoleCodes())));
        actorMapper.updateById(row);
        return toView(snapshotOf(row), row);
    }

    @Transactional
    public RoleView saveRole(Long id, RoleSaveReq req) {
        requireAdmin();
        PfRole row = roleMapper.selectById(id);
        if (row == null) throw new IllegalArgumentException("角色不存在");
        if (req != null && req.getName() != null && !req.getName().isBlank()) {
            row.setRoleName(req.getName().trim());
        }
        if (req != null) {
            row.setEntries(join(cleanEntries(req.getEntries())));
        }
        roleMapper.updateById(row);
        return toRole(row);
    }

    private PfActor adopt(Map<String, Object> payload) {
        String uid = str(payload.get("uid"));
        PfActor row = actorMapper.selectOne(new LambdaQueryWrapper<PfActor>().eq(PfActor::getGoociUid, uid));
        if (row != null && !instanceEnterId.isEmpty() && !instanceEnterId.equals(row.getEnterId())) {
            throw new IllegalArgumentException("不属于当前企业");
        }
        boolean first = row == null;
        if (first) {
            row = new PfActor();
            row.setGoociUid(uid);
            row.setRoleCodes(bootstrapRole());
        }
        row.setDisplayName(nz(str(payload.get("name")), "未命名"));
        row.setMobile(str(payload.get("mobile")));
        row.setJobTitle(nz(str(payload.get("title")), "员工"));
        row.setEnterId(str(payload.get("enterId")));
        row.setLastEntry(str(payload.get("entry")));
        row.setLastSeen(LocalDateTime.now());
        if (first) actorMapper.insert(row);
        else actorMapper.updateById(row);
        return row;
    }

    private String bootstrapRole() {
        Long admins = actorMapper.selectCount(new LambdaQueryWrapper<PfActor>()
                .like(PfActor::getRoleCodes, "admin"));
        return admins == null || admins == 0 ? "admin" : "";
    }

    private CurrentActor.Snapshot snapshotOf(PfActor row) {
        List<String> roleCodes = split(row.getRoleCodes());
        Set<String> entries = new LinkedHashSet<>();
        boolean admin = false;
        if (!roleCodes.isEmpty()) {
            List<PfRole> roles = roleMapper.selectList(new LambdaQueryWrapper<PfRole>()
                    .in(PfRole::getRoleCode, roleCodes));
            for (PfRole role : roles) {
                if (role.getAdminFlag() != null && role.getAdminFlag() == 1) admin = true;
                entries.addAll(split(role.getEntries()));
            }
        }
        if (admin) entries.addAll(ENTRY_SET);
        return new CurrentActor.Snapshot(
                row.getGoociUid(),
                nz(row.getDisplayName(), "未命名"),
                row.getGoociUid(),
                nz(row.getJobTitle(), "员工"),
                nz(row.getEnterId(), ""),
                List.copyOf(roleCodes),
                Set.copyOf(entries),
                admin);
    }

    private ActorView toView(CurrentActor.Snapshot snapshot) {
        ActorView view = new ActorView();
        view.setGoociUid(snapshot.id());
        view.setName(snapshot.name());
        view.setTitle(snapshot.title());
        view.setRoles(new ArrayList<>(snapshot.roles()));
        view.setEntries(new ArrayList<>(snapshot.entries()));
        view.setAdmin(snapshot.admin());
        return view;
    }

    private ActorView toView(CurrentActor.Snapshot snapshot, PfActor row) {
        ActorView view = toView(snapshot);
        view.setId(row.getId());
        view.setMobile(row.getMobile());
        view.setLastEntry(row.getLastEntry());
        return view;
    }

    private RoleView toRole(PfRole row) {
        RoleView view = new RoleView();
        view.setId(row.getId());
        view.setCode(row.getRoleCode());
        view.setName(row.getRoleName());
        view.setEntries(split(row.getEntries()));
        view.setAdmin(row.getAdminFlag() != null && row.getAdminFlag() == 1);
        return view;
    }

    private void requireAdmin() {
        if (!CurrentActor.get().admin()) throw new IllegalArgumentException("只有管理员能配身份权限");
    }

    private List<String> cleanRoles(List<String> raw) {
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        List<PfRole> all = roleMapper.selectList(null);
        Set<String> known = new LinkedHashSet<>();
        for (PfRole role : all) known.add(role.getRoleCode());
        if (raw != null) {
            for (String item : raw) {
                if (item != null && known.contains(item.trim())) codes.add(item.trim());
            }
        }
        return new ArrayList<>(codes);
    }

    private List<String> cleanEntries(List<String> raw) {
        LinkedHashSet<String> entries = new LinkedHashSet<>();
        if (raw != null) {
            for (String item : raw) {
                if (item != null && ENTRY_SET.contains(item.trim())) entries.add(item.trim());
            }
        }
        return new ArrayList<>(entries);
    }

    private List<String> split(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null || csv.isBlank()) return out;
        for (String part : csv.split(",")) {
            if (!part.isBlank()) out.add(part.trim());
        }
        return out;
    }

    private String join(List<String> items) {
        return String.join(",", items);
    }

    private String str(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    private String nz(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
