package com.gooci.console.service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;
import jakarta.annotation.PreDestroy;
import static com.gooci.console.service.SkillLibrary.require;

/** Internal task leases. Only the authenticated task dispatcher may open a lease.
 * Never populate approvedSelection from a model tool call or a browser request.
 * A lease is local to the same worker as SkillRunner's cancellation registry.
 */
@Service
public final class SkillExecutionTasks {
    private static final long TTL = Duration.ofMinutes(10).toNanos();
    private final SkillRunner runner;
    private final Map<UUID, Lease> leases = new ConcurrentHashMap<>();
    private final Semaphore slots = new Semaphore(256);
    private final ScheduledThreadPoolExecutor expiry = new ScheduledThreadPoolExecutor(1,
        Thread.ofPlatform().daemon().name("skill-lease-expiry").factory());

    public SkillExecutionTasks(SkillRunner runner) {
        this.runner = runner;
        expiry.setRemoveOnCancelPolicy(true);
    }

    private static final class Lease {
        final String tenant, employee;
        final Set<UUID> allowed;
        final Set<UUID> started = new HashSet<>();
        final long deadline = System.nanoTime() + TTL;
        ScheduledFuture<?> timer;
        UUID running;
        Thread owner;
        boolean closed;
        final ExchangeGuard.Scope scope;
        Lease(String tenant, String employee, Set<UUID> allowed, ExchangeGuard.Scope scope) {
            this.tenant = tenant;
            this.employee = employee;
            this.allowed = Set.copyOf(allowed);
            this.scope = scope;
        }
    }

    // The local lease ID stays opaque; scoped executions share the durable task ID for
    // uniqueness and cancellation. No scope means legacy scripts with no file access.
    UUID open(String tenant, String employee, Set<UUID> approvedSelection, ExchangeGuard.Scope scope) {
        require(tenant != null && !tenant.isBlank() && employee != null && !employee.isBlank(), "缺少任务身份");
        require(approvedSelection != null && !approvedSelection.isEmpty(), "当前任务未选择可执行智能体");
        Lease lease = new Lease(tenant, employee, approvedSelection, scope);
        UUID id = scope == null ? UUID.randomUUID() : scope.task();
        require(slots.tryAcquire(), "智能体任务过多，请稍后再试");
        try {
            synchronized (lease) {
                require(leases.putIfAbsent(id, lease) == null, "无法分配智能体任务");
                lease.timer = expiry.schedule(() -> close(id, lease), TTL, TimeUnit.NANOSECONDS);
            }
            return id;
        } catch (RuntimeException ex) {
            leases.remove(id, lease);
            slots.release();
            throw ex;
        }
    }

    private Lease owned(String tenant, String employee, UUID id) {
        Lease lease = id == null ? null : leases.get(id);
        require(lease != null && lease.tenant.equals(tenant) && lease.employee.equals(employee), "任务不存在或已结束");
        return lease;
    }

    public String execute(String tenant, String employee, UUID id, UUID revision, String input) {
        Lease lease = owned(tenant, employee, id);
        synchronized (lease) {
            require(!lease.closed && System.nanoTime() - lease.deadline < 0, "任务已结束");
            require(revision != null && lease.allowed.contains(revision), "本次任务未授权该版本");
            require(input != null && input.length() <= 8192, "脚本输入无效");
            require(lease.running == null, "当前任务正在执行脚本");
            require(lease.started.add(revision), "该版本已提交，请勿重复执行");
            lease.running = revision;
            lease.owner = Thread.currentThread();
        }
        try {
            var scope = lease.scope == null ? null : lease.scope.version(revision);
            String result = runner.run(tenant, employee, id, revision, input, scope);
            synchronized (lease) {
                require(!lease.closed && System.nanoTime() - lease.deadline < 0, "任务已结束，结果已丢弃");
                return result;
            }
        } finally {
            synchronized (lease) {
                lease.running = null;
                lease.owner = null;
            }
        }
    }

    public void finish(String tenant, String employee, UUID id) {
        close(id, owned(tenant, employee, id));
    }

    private void close(UUID id, Lease lease) {
        synchronized (lease) {
            if (!leases.remove(id, lease)) return;
            lease.closed = true;
            if (lease.timer != null) lease.timer.cancel(false);
            slots.release();
            // Also cover cancellation before the runner has registered its FutureTask.
            if (lease.running != null && !runner.cancel(lease.tenant, lease.employee, id, lease.running)) {
                lease.owner.interrupt();
            }
        }
    }

    @PreDestroy
    void shutdown() {
        expiry.shutdownNow();
        leases.forEach(this::close);
    }
}
