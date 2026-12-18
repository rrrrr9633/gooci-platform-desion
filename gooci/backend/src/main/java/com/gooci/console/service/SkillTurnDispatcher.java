package com.gooci.console.service;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.gooci.console.service.SkillLibrary.require;

/** Only the authenticated gateway may retain the execution handle. Never bind Turn to JSON. */
@Service
@org.springframework.scheduling.annotation.EnableScheduling
public final class SkillTurnDispatcher {
    private final JdbcTemplate db;
    private final SkillExecutionTasks tasks;
    private final ExchangeGuard guard;
    private record Owner(String deployment, String tenant, String employee) {}
    private record Lease(Owner owner, Turn turn, long deadline) {
        boolean matches(Owner expected, String session) {
            return owner.equals(expected) && Objects.equals(session, turn.session());
        }
    }
    private final Map<UUID, Lease> leases = new HashMap<>();
    private static final long TTL = java.util.concurrent.TimeUnit.MINUTES.toNanos(10);
    public record Handle(UUID turnId, Set<UUID> revisions) {}

    public SkillTurnDispatcher(JdbcTemplate db, SkillExecutionTasks tasks, ExchangeGuard guard) {
        this.db = db;
        this.tasks = tasks;
        this.guard = guard;
    }

    public Handle register(String deployment, String tenant, String employee, Collection<UUID> resolved,
                           ExchangeGuard.Scope scope) {
        require(deployment != null && !deployment.isBlank(), "缺少部署身份");
        if (scope != null) {
            var o = scope.owner();
            require(deployment.equals(o.deployment()) && tenant.equals(o.tenant()) && employee.equals(o.user())
                    && scope.task() != null && scope.version() == null, "任务身份不一致");
        }
        var candidate = begin(tenant, employee, resolved);
        if (candidate.isEmpty()) return new Handle(null, Set.of());
        var owner = new Owner(deployment, tenant, employee);
        var turn = candidate.get();
        synchronized (leases) {
            // A retry of begin must not allocate another execution lease for the same task.
            if (scope != null) {
                for (var entry : leases.entrySet()) {
                    Lease lease = entry.getValue();
                    if (!scope.equals(lease.turn().scope)) continue;
                    require(System.nanoTime() - lease.deadline() < 0 && turn.revisions().equals(lease.turn().revisions()),
                            "任务已过期或可执行版本已变化");
                    return new Handle(entry.getKey(), turn.revisions());
                }
            }
            require(leases.size() < 1024 && leases.values().stream().filter(l -> l.owner().equals(owner)).count() < 16,
                    "执行任务过多，请稍后再试");
            UUID id = UUID.randomUUID();
            turn.scope = scope;
            leases.put(id, new Lease(owner, turn, System.nanoTime() + TTL));
            return new Handle(id, turn.revisions());
        }
    }

    public String run(String deployment, String tenant, String employee, String session, UUID id, UUID revision, String input) {
        Lease lease;
        synchronized (leases) {
            lease = leases.get(id);
            require(lease != null && lease.matches(new Owner(deployment, tenant, employee), session)
                    && System.nanoTime() - lease.deadline() < 0, "执行任务不可用");
        }
        return lease.turn().execute(revision, input);
    }

    public void finish(String deployment, String tenant, String employee, String session, UUID id) {
        Lease lease;
        synchronized (leases) {
            lease = leases.get(id);
            if (lease == null || !lease.matches(new Owner(deployment, tenant, employee), session)) return;
            leases.remove(id);
        }
        lease.turn().close();
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 10000)
    public void expireTurns() {
        List<Turn> expired = new ArrayList<>();
        synchronized (leases) {
            long now = System.nanoTime();
            leases.values().removeIf(lease -> {
                if (now - lease.deadline() < 0) return false;
                expired.add(lease.turn());
                return true;
            });
        }
        expired.forEach(Turn::close);
    }

    // An instruction-only turn must not consume a runner slot or require a runtime.
    public Optional<Turn> begin(String tenant, String employee, Collection<UUID> resolvedSelection) {
        require(tenant != null && !tenant.isBlank() && employee != null && !employee.isBlank(), "缺少员工身份");
        require(resolvedSelection != null, "缺少本次任务的智能体选择");
        if (resolvedSelection.isEmpty()) return Optional.empty();
        Set<UUID> selected = new LinkedHashSet<>(resolvedSelection);
        require(!selected.contains(null) && selected.size() == resolvedSelection.size(), "智能体版本无效或重复");
        Set<UUID> executable = new LinkedHashSet<>();
        var ready = new HashMap<Boolean, Boolean>();
        var rows = db.query("""
            SELECT a.revision_id, d.run_python,
                   r.enterprise_id = ? AND r.package_bytes IS NOT NULL
                   AND d.approved AND (d.run_python <> d.run_js) AS executable
              FROM gooci_console.available_ai_skills(?,?) a
              JOIN gooci_console.tm_ai_skill_revision r ON r.revision_id = a.revision_id
              LEFT JOIN gooci_console.tr_ai_skill_review d ON d.revision_id = a.revision_id
             WHERE a.revision_id = ANY (CAST(? AS uuid[]))
            """, (rs,i) -> Map.entry(rs.getObject(1, UUID.class), rs.getBoolean(3) && ready.computeIfAbsent(rs.getBoolean(2), SkillRunner::ready)),
            tenant, tenant, employee, selected.toArray(UUID[]::new));
        for (var row : rows) {
            require(selected.remove(row.getKey()), "智能体审核记录不唯一");
            if (row.getValue()) executable.add(row.getKey());
        }
        require(selected.isEmpty(), "智能体已撤权或版本已变化，请重新选择");
        if (executable.isEmpty()) return Optional.empty();
        return Optional.of(new Turn(tenant, employee, Set.copyOf(executable)));
    }

    public final class Turn implements AutoCloseable {
        private final String tenant, employee;
        private final Set<UUID> allowed;
        private ExchangeGuard.Scope scope;
        private UUID task;
        private boolean closed;

        private Turn(String tenant, String employee, Set<UUID> allowed) {
            this.tenant = tenant;
            this.employee = employee;
            this.allowed = allowed;
        }
        private String session() { return scope == null ? null : scope.owner().session(); }
        public Set<UUID> revisions() { return allowed; }

        public String execute(UUID revision, String text) {
            UUID id;
            synchronized (this) {
                require(!closed && revision != null && allowed.contains(revision), "本次任务未开放此脚本");
                require(text != null && text.length() <= 8192, "脚本输入无效");
                if (task == null) task = tasks.open(tenant, employee, allowed, scope);
                id = task;
            }
            return tasks.execute(tenant, employee, id, revision, text);
        }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            try {
                if (scope != null) guard.finish(scope);
            } finally {
                if (task != null) tasks.finish(tenant, employee, task);
            }
        }
    }
}
