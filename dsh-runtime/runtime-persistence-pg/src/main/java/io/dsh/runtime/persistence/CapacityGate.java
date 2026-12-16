package io.dsh.runtime.persistence;

import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * The node's database concurrency, its only capacity setting: at most {@code permits} operations hold a business
 * transaction at once (function calls, page queries, dev data and CRUD). There is no per-tenant or per-application cap.
 * When all permits are held a request waits at most {@code queueWaitMillis} from its arrival, then fails with
 * {@code RESOURCE_LIMIT} / {@code queue_timeout}; a request whose predicted wait already exceeds its remaining time fails
 * at once with the same rule, and beyond {@code queueLimit} waiting requests with {@code queue_full}.
 * <p>
 * Fairness only orders the queue: a released permit goes to the waiting tenant that currently holds the fewest permits
 * (ties: the earliest waiting request), and within a tenant requests are served in arrival order. Without contention one
 * tenant can hold every permit; under contention the permits held per tenant even out, so a tenant with slow calls
 * cannot accumulate them, which plain round-robin would allow.
 */
public final class CapacityGate {
    private static final System.Logger LOG = System.getLogger(CapacityGate.class.getName());
    /** Releases observed before the predicted wait is trusted for early rejection. */
    private static final int RATE_SAMPLES = 16;

    public record Settings(int permits, long queueWaitMillis, int queueLimit) {
        public Settings {
            if (permits < 1 || permits > 1024 || queueWaitMillis < 0 || queueWaitMillis > 10_000 || queueLimit < 0 || queueLimit > 100_000)
                throw new IllegalArgumentException("Invalid capacity settings");
        }
    }

    /** Counters since start; {@code rejectedByTenant} holds the tenants with at least one rejection. */
    public record Snapshot(int permits, int held, int waiting, long admitted, long queued, long queueTimeouts, long earlyRejects,
                           long queueFull, long maxWaitMillis, long totalWaitMillis, Map<UUID, Long> rejectedByTenant) {}

    private final Settings settings;
    private final LongSupplier clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<UUID, Integer> heldBy = new HashMap<>();
    private final Map<UUID, ArrayDeque<Waiter>> queues = new HashMap<>();
    private final Map<UUID, Long> rejectedByTenant = new HashMap<>();
    private int held, waiting;
    private long admitted, queued, queueTimeouts, earlyRejects, queueFull, maxWait, totalWait;
    /** Smoothed time a permit is held, nanoseconds; trusted once {@link #RATE_SAMPLES} releases were seen. */
    private double holdNanos;
    private int holdSamples;

    public CapacityGate(Settings settings) { this(settings, System::nanoTime); }

    /** For tests: {@code clock} replaces {@link System#nanoTime()}, also for the arrival passed to {@link #enter(UUID, long)}. */
    CapacityGate(Settings settings, LongSupplier clock) {
        this.settings = Objects.requireNonNull(settings);
        this.clock = Objects.requireNonNull(clock);
    }

    public Settings settings() { return settings; }

    /** A held permit; closing it (idempotent) hands it to the next waiting request. */
    public final class Permit implements AutoCloseable {
        private final UUID tenant;
        private final long queuedMillis, acquired;
        private boolean released;
        private Permit(UUID tenant, long queuedMillis, long acquired) { this.tenant = tenant; this.queuedMillis = queuedMillis; this.acquired = acquired; }
        /** Time spent waiting for this permit. */
        public long queuedMillis() { return queuedMillis; }
        @Override public void close() {
            lock.lock();
            try {
                if (released) return;
                released = true;
                long now = clock.getAsLong();
                long hold = Math.max(0, now - acquired);
                holdNanos = holdSamples == 0 ? hold : holdNanos * 0.9 + hold * 0.1;
                if (holdSamples < RATE_SAMPLES) holdSamples++;
                release(tenant, now);
            } finally { lock.unlock(); }
        }
    }

    private static final class Waiter {
        final UUID tenant;
        final long arrival;
        final Condition granted;
        boolean admitted;
        long admittedAt;
        Waiter(UUID tenant, long arrival, Condition granted) { this.tenant = tenant; this.arrival = arrival; this.granted = granted; }
    }

    /** A permit for {@code tenant}, waiting from now. */
    public Permit enter(UUID tenant) { return enter(tenant, clock.getAsLong()); }

    /** A permit for {@code tenant}; {@code arrivalNanos} ({@link System#nanoTime()}) is when the request arrived. */
    public Permit enter(UUID tenant, long arrivalNanos) {
        Objects.requireNonNull(tenant);
        long deadline = arrivalNanos + TimeUnit.MILLISECONDS.toNanos(settings.queueWaitMillis());
        lock.lock();
        try {
            if (held < settings.permits() && waiting == 0) {
                take(tenant);
                admitted++;
                return new Permit(tenant, 0, clock.getAsLong());
            }
            if (waiting >= settings.queueLimit()) { queueFull++; rejected(tenant); throw full(); }
            long remaining = deadline - clock.getAsLong();
            if (remaining <= 0 || predictedWait(tenant) > remaining) {
                earlyRejects++; rejected(tenant);
                throw timeout();
            }
            var waiter = new Waiter(tenant, arrivalNanos, lock.newCondition());
            queues.computeIfAbsent(tenant, t -> new ArrayDeque<>()).addLast(waiter);
            waiting++;
            queued++;
            boolean interrupted = false;
            try {
                while (!waiter.admitted) {
                    long left = deadline - clock.getAsLong();
                    if (left <= 0) break;
                    try { waiter.granted.awaitNanos(left); }
                    catch (InterruptedException e) { interrupted = true; break; }
                }
            } finally {
                if (!waiter.admitted) {
                    var queue = queues.get(tenant);
                    if (queue != null && queue.remove(waiter)) {
                        waiting--;
                        if (queue.isEmpty()) queues.remove(tenant);
                    }
                }
            }
            if (interrupted) {
                // Handed a permit while being cancelled: pass it on. It was never used, so it is not a hold sample.
                if (waiter.admitted) release(tenant, clock.getAsLong());
                Thread.currentThread().interrupt();
                throw new PlatformException(ErrorCode.RESOURCE_LIMIT, "请求已取消", Map.of("rule", "queue_cancelled"));
            }
            if (!waiter.admitted) { queueTimeouts++; rejected(tenant); throw timeout(); }
            long waited = TimeUnit.NANOSECONDS.toMillis(clock.getAsLong() - arrivalNanos);
            admitted++;
            totalWait += waited;
            maxWait = Math.max(maxWait, waited);
            return new Permit(tenant, waited, waiter.admittedAt);
        } finally { lock.unlock(); }
    }

    public Snapshot snapshot() {
        lock.lock();
        try {
            return new Snapshot(settings.permits(), held, waiting, admitted, queued, queueTimeouts, earlyRejects, queueFull, maxWait, totalWait,
                    Map.copyOf(rejectedByTenant));
        } finally { lock.unlock(); }
    }

    /** Caller holds the lock. */
    private void take(UUID tenant) { held++; heldBy.merge(tenant, 1, Integer::sum); }

    /** Caller holds the lock. Frees the tenant's permit and hands it to the next waiter, if any, which holds it from {@code now}. */
    private void release(UUID tenant, long now) {
        held--;
        heldBy.computeIfPresent(tenant, (t, n) -> n <= 1 ? null : n - 1);
        Waiter next = next();
        if (next == null) return;
        next.admitted = true;
        next.admittedAt = now;
        take(next.tenant);
        next.granted.signal();
    }

    /** Removes and returns the head of the waiting tenant holding the fewest permits (ties: earliest arrival). Caller holds the lock. */
    private Waiter next() {
        ArrayDeque<Waiter> best = null; UUID bestTenant = null; int bestHeld = Integer.MAX_VALUE;
        for (var entry : queues.entrySet()) {
            var head = entry.getValue().peekFirst();
            if (head == null) continue;
            int h = heldBy.getOrDefault(entry.getKey(), 0);
            if (h < bestHeld || (h == bestHeld && head.arrival < best.peekFirst().arrival)) { best = entry.getValue(); bestTenant = entry.getKey(); bestHeld = h; }
        }
        if (best == null) return null;
        var waiter = best.pollFirst();
        waiting--;
        if (best.isEmpty()) queues.remove(bestTenant);
        return waiter;
    }

    /**
     * Expected wait of a new request of {@code tenant}: the releases it needs, i.e. one for itself, its own tenant's queue
     * and the queues of tenants holding no more permits than it, times the interval between releases while every permit is
     * in use, which is the recent hold time divided by the permits. 0 while the hold time is unknown.
     * <p>
     * The hold time is learnt from every release, whether or not a request waits. Measuring the hand-offs to waiting
     * requests instead would count the idle time between two busy periods as one slow hand-off, and could not correct a
     * prediction that is too high: it rejects the very requests whose hand-off would be the next measurement.
     * Caller holds the lock.
     */
    private long predictedWait(UUID tenant) {
        if (holdSamples < RATE_SAMPLES) return 0;
        int mine = heldBy.getOrDefault(tenant, 0);
        long ahead = 1;
        for (var entry : queues.entrySet())
            if (entry.getKey().equals(tenant) || heldBy.getOrDefault(entry.getKey(), 0) <= mine) ahead += entry.getValue().size();
        return (long) (ahead * holdNanos / settings.permits());
    }

    private void rejected(UUID tenant) {
        rejectedByTenant.merge(tenant, 1L, Long::sum);
        long total = queueTimeouts + earlyRejects + queueFull;
        if (Long.bitCount(total) == 1) LOG.log(System.Logger.Level.WARNING,
                "Database concurrency saturated: rejected={0} (timeouts={1} early={2} full={3}) permits={4} waiting={5}",
                total, queueTimeouts, earlyRejects, queueFull, settings.permits(), waiting);
    }

    private PlatformException timeout() {
        return new PlatformException(ErrorCode.RESOURCE_LIMIT, "当前访问较多，请稍后重试",
                Map.of("rule", "queue_timeout", "retryAfterSeconds", "1"));
    }
    private PlatformException full() {
        return new PlatformException(ErrorCode.RESOURCE_LIMIT, "当前访问较多，请稍后重试",
                Map.of("rule", "queue_full", "retryAfterSeconds", "1"));
    }
}
