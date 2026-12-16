package io.dsh.runtime.dispatcher;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import javax.crypto.spec.SecretKeySpec;

/**
 * A fixed pool of dispatch-mode Worker JVMs. Each runs up to {@code slots} invocations of any tenant, application and
 * environment at a time (decision D2 in docs/m5-capacity.md: one shared isolate per process, a fresh context per
 * invocation), so a new application environment never waits for a JVM to start. A child gets a cleared environment, no
 * credential and its own random envelope key, handed over as the first stdin line; requests for it are signed with that
 * key. Lines of concurrent invocations interleave on the pipes; the pool routes every stdout line to its invocation by
 * the key {@code keyOf} reads from it (the execution ID).
 * <p>
 * An invocation goes to the process with the fewest invocations running among those that have said they are ready, then
 * among those still warming up. While it runs, the Worker may send capability {@code call} lines; each is passed to the
 * caller's handler on the invoking thread and its answer written back to the Worker's stdin.
 * <p>
 * Replacement: a process is due after {@code maxCalls} invocations or {@code maxAgeMillis} (each draws its own limit
 * between 85% and 100%, so processes started together are not replaced together). A due process keeps serving until
 * enough fresh processes are ready, then drains: it gets no new invocations, and once its running ones have finished its
 * stdin is closed. A reply the caller marks as retiring drains its process at once. A process that misses the deadline,
 * breaks the protocol or exits is killed or removed, which fails the invocations still running on it, and replaced.
 */
public final class WorkerPool implements AutoCloseable {
    public static final int MAX_OUTPUT_BYTES = 512 * 1024;
    private static final int MAX_DIAGNOSTIC_CHARS = 4096;
    private static final System.Logger LOG = System.getLogger(WorkerPool.class.getName());
    private static final Object EOF = new Object();
    private static final String CALL = "{\"call\":", READY = "{\"ready\":";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** A process that exits this soon after its start delays the next start, so a broken command does not spin. */
    private static final long EARLY_EXIT_NANOS = TimeUnit.SECONDS.toNanos(10), RESTART_DELAY_NANOS = TimeUnit.SECONDS.toNanos(2);

    /**
     * @param workers       processes kept running (due and draining ones are replaced)
     * @param slots         invocations a process runs at once
     * @param maxCalls      invocations after which a process is replaced
     * @param maxAgeMillis  age after which a process is replaced
     * @param startupMillis extra time an invocation may wait when its process has not said it is ready yet
     */
    public record Settings(int workers, int slots, long maxCalls, long maxAgeMillis, long startupMillis) {
        public Settings {
            if (workers < 1 || workers > 256 || slots < 1 || slots > 64 || maxCalls < 1 || maxAgeMillis < 1 || startupMillis < 0)
                throw new IllegalArgumentException("Invalid Worker pool settings");
        }
    }

    /**
     * {@code stdout}: the reply line, empty when there is none. {@code start}: {@code ready} (the process had warmed up),
     * {@code warming} or {@code unavailable} (no process could take it in time). {@code stderrTail} is for server logs
     * only, never an API response.
     */
    public record Result(boolean timedOut, int exitCode, String stdout, String stderrTail, long elapsedMs, String start) {}

    /** Signs envelopes for one Worker with the key only it and this pool hold. */
    @FunctionalInterface public interface Signer { String sign(String envelopeJson); }

    private final List<String> command;
    private final Settings settings;
    private final Function<String, String> keyOf;
    private final ArrayList<Child> children = new ArrayList<>();
    private final ScheduledExecutorService maintenance;
    private int starting;
    private long restartAfter;
    private boolean closed;

    /**
     * @param keyOf the invocation key of a Worker's stdout line (a {@code call} line or a reply), or null when it has none;
     *              it must not throw
     */
    public WorkerPool(List<String> workerCommand, Settings settings, Function<String, String> keyOf) {
        if (workerCommand == null || workerCommand.isEmpty()) throw new IllegalArgumentException("Worker command required");
        var full = new ArrayList<>(workerCommand);
        full.addAll(List.of("--dispatch", "--slots", Integer.toString(settings.slots())));
        this.command = List.copyOf(full);
        this.settings = settings;
        this.keyOf = keyOf;
        this.maintenance = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("dsh-worker-pool").factory());
        maintenance.scheduleWithFixedDelay(this::maintain, 1, 1, TimeUnit.SECONDS);
        synchronized (this) { replenish(); }
    }

    /**
     * One invocation under {@code key}, unique among those running. {@code request} builds the request line for the chosen
     * process (with its {@link Signer}); {@code calls} maps each capability {@code call} line to its answer line on the
     * invoking thread, null meaning a protocol violation, which kills the process; {@code retiring} tells from the reply
     * whether the process must be drained. {@code timeoutMillis} bounds the wait for the reply (plus the startup
     * allowance for a process still warming up); past it the process is presumed stuck and killed.
     */
    public Result launch(String key, Function<Signer, String> request, long timeoutMillis, Predicate<String> retiring, UnaryOperator<String> calls) {
        long started = System.nanoTime();
        var execution = new Execution(key);
        Child child;
        try { child = assign(execution, started + TimeUnit.MILLISECONDS.toNanos(timeoutMillis + settings.startupMillis())); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Dispatch interrupted");
        }
        if (child == null) return new Result(false, -1, "", "", elapsed(started), "unavailable");
        String start = execution.ready ? "ready" : "warming";
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis + (execution.ready ? 0 : settings.startupMillis()));
        try {
            child.write(request.apply(child::sign), false);
            while (true) {
                long left = deadline - System.nanoTime();
                Object next = left <= 0 ? null : execution.lines.poll(left, TimeUnit.NANOSECONDS);
                if (next == null) {
                    child.kill("missed the deadline of execution " + key);
                    return new Result(true, -1, "", child.stderrTail(), elapsed(started), start);
                }
                if (next == EOF) return new Result(false, child.exitCode(), "", child.stderrTail(), elapsed(started), start);
                String line = (String) next;
                if (line.startsWith(CALL)) {
                    String answer = calls == null ? null : calls.apply(line);
                    if (answer == null) {
                        child.kill("sent a rejected capability call for execution " + key);
                        return new Result(false, -1, "", child.stderrTail(), elapsed(started), start);
                    }
                    child.write(answer, false);
                    continue;
                }
                if (retiring.test(line)) drain(child);
                return new Result(false, -1, line, child.stderrTail(), elapsed(started), start);
            }
        } catch (InterruptedException e) {
            child.kill("dispatch interrupted");
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Dispatch interrupted");
        } finally {
            release(child, execution);
        }
    }

    /** Stops every process; invocations still running fail, later ones find no process. */
    @Override public void close() {
        List<Child> stopped;
        synchronized (this) {
            closed = true;
            stopped = new ArrayList<>(children);
            children.clear();
            notifyAll();
        }
        maintenance.shutdownNow();
        stopped.forEach(child -> child.process.destroyForcibly());
    }

    /** Processes currently in the pool, including due and draining ones (tests). */
    synchronized List<Long> pids() { return children.stream().map(c -> c.process.pid()).toList(); }

    /** Processes that have said they are ready and are not draining (tests). */
    synchronized int ready() { return (int) children.stream().filter(c -> c.ready && !c.draining && !c.dead).count(); }

    /** The process with the fewest invocations running, preferring ready ones and fresh over due ones; registers the invocation. */
    private synchronized Child assign(Execution execution, long until) throws InterruptedException {
        while (true) {
            if (closed) return null;
            long now = System.nanoTime();
            Child best = null;
            for (var child : children) {
                if (child.dead || child.draining || child.inFlight >= settings.slots()) continue;
                if (best == null || preferred(child, best, now)) best = child;
            }
            if (best != null) {
                best.inFlight++;
                best.calls++;
                execution.ready = best.ready;
                best.executions.put(execution.key, execution);
                return best;
            }
            replenish();
            long left = until - now;
            if (left <= 0) return null;
            TimeUnit.NANOSECONDS.timedWait(this, left);
        }
    }

    private boolean preferred(Child a, Child b, long now) {
        if (a.ready != b.ready) return a.ready;
        boolean aDue = due(a, now), bDue = due(b, now);
        if (aDue != bDue) return !aDue;
        if (a.inFlight != b.inFlight) return a.inFlight < b.inFlight;
        return a.calls > b.calls;
    }

    private boolean due(Child child, long now) {
        return child.due || child.calls >= settings.maxCalls() || now - child.startedAt > child.maxAgeNanos;
    }

    private void release(Child child, Execution execution) {
        Child finished = null;
        synchronized (this) {
            child.executions.remove(execution.key, execution);
            child.inFlight--;
            if (child.draining && child.inFlight == 0 && children.remove(child)) finished = child;
            notifyAll();
        }
        if (finished != null) finished.retire();
    }

    /** No new invocations for this process; it is closed once its running ones have finished, and replaced. */
    private void drain(Child child) {
        synchronized (this) {
            if (child.draining) return;
            child.draining = true;
            LOG.log(System.Logger.Level.INFO, "Worker {0} drains after a retiring reply", child.process.pid());
            replenish();
        }
    }

    /** The reader saw the end of the process's output: its running invocations fail, and it is replaced. */
    private void died(Child child) {
        synchronized (this) {
            child.dead = true;
            children.remove(child);
            if (System.nanoTime() - child.startedAt < EARLY_EXIT_NANOS && child.calls == 0) restartAfter = System.nanoTime() + RESTART_DELAY_NANOS;
            replenish();
            notifyAll();
        }
        child.process.destroyForcibly();
        child.executions.values().forEach(execution -> execution.lines.add(EOF));
    }

    private void markReady(Child child) {
        synchronized (this) {
            child.ready = true;
            rotate(System.nanoTime());
            notifyAll();
        }
    }

    /** Every second: mark due processes, drain them once enough fresh ones are ready, close drained ones, replace. */
    private void maintain() {
        var finished = new ArrayList<Child>();
        synchronized (this) {
            if (closed) return;
            long now = System.nanoTime();
            for (var child : children) if (!child.due && due(child, now)) child.due = true;
            rotate(now);
            for (var iterator = children.iterator(); iterator.hasNext(); ) {
                var child = iterator.next();
                if (child.draining && child.inFlight == 0) { iterator.remove(); finished.add(child); }
            }
            replenish();
            notifyAll();
        }
        finished.forEach(Child::retire);
    }

    /** Caller holds the lock. Due processes drain once the fresh ready ones alone fill the pool. */
    private void rotate(long now) {
        long fresh = children.stream().filter(c -> c.ready && !c.dead && !c.draining && !due(c, now)).count();
        if (fresh < settings.workers()) return;
        for (var child : children) if (!child.draining && due(child, now)) child.draining = true;
    }

    /** Caller holds the lock. Starts processes in the background until the fresh ones fill the pool. */
    private void replenish() {
        if (closed || System.nanoTime() < restartAfter) return;
        long now = System.nanoTime();
        long fresh = children.stream().filter(c -> !c.dead && !c.draining && !due(c, now)).count();
        for (long missing = settings.workers() - fresh - starting; missing > 0; missing--) {
            starting++;
            Thread.ofVirtual().start(() -> {
                Child child = null;
                try { child = start(); }
                catch (RuntimeException e) { LOG.log(System.Logger.Level.WARNING, "Worker could not be started"); }
                boolean kept;
                synchronized (this) {
                    starting--;
                    kept = child != null && !closed;
                    if (kept) children.add(child);
                    else if (child == null) restartAfter = System.nanoTime() + RESTART_DELAY_NANOS;
                    notifyAll();
                }
                if (child != null && !kept) child.process.destroyForcibly();
                else if (child != null) child.startReading();
            });
        }
    }

    private Child start() {
        var builder = new ProcessBuilder(command);
        var environment = builder.environment();
        String path = System.getenv("PATH"), home = System.getenv("HOME"), lang = System.getenv("LANG");
        environment.clear();
        if (path != null) environment.put("PATH", path);
        if (home != null) environment.put("HOME", home);
        environment.put("LANG", lang == null ? "en_US.UTF-8" : lang);
        long age = TimeUnit.MILLISECONDS.toNanos(settings.maxAgeMillis());
        byte[] key = new byte[io.dsh.runtime.contract.ExecutionEnvelope.KEY_BYTES];
        RANDOM.nextBytes(key);
        try {
            var child = new Child(builder.start(), age - (long) (age * 0.15 * ThreadLocalRandom.current().nextDouble()), key);
            // The handshake waits in the pipe while the Worker warms up; it reads it before its first request.
            child.write("{\"envelopeKey\":\"" + Base64.getEncoder().encodeToString(key) + "\"}", false);
            return child;
        } catch (Exception e) { throw new IllegalStateException("Worker could not be started"); }
    }

    private static long elapsed(long started) { return (System.nanoTime() - started) / 1_000_000; }

    /** One invocation: the lines its process sent for it, then EOF if the process ended first. */
    private static final class Execution {
        final String key;
        final BlockingQueue<Object> lines = new LinkedBlockingQueue<>();
        boolean ready;
        Execution(String key) { this.key = key; }
    }

    /** A started Worker. Its stdout is split into lines and routed, its stderr tail kept from the start, so no pipe fills. */
    private final class Child {
        final Process process;
        final OutputStream stdin;
        final long startedAt = System.nanoTime();
        final long maxAgeNanos;
        final Map<String, Execution> executions = new ConcurrentHashMap<>();
        private final SecretKeySpec key;
        private final StringBuilder stderr = new StringBuilder();
        private record Write(String line, boolean close) {}
        private final ArrayDeque<Write> writes = new ArrayDeque<>();
        private boolean writing;
        // Guarded by the pool lock.
        int inFlight;
        long calls;
        boolean ready, due, draining, dead;

        Child(Process process, long maxAgeNanos, byte[] key) {
            this.process = process;
            this.maxAgeNanos = maxAgeNanos;
            this.key = new SecretKeySpec(key, "HmacSHA256");
            this.stdin = process.getOutputStream();
        }

        /** Platform threads: they block on the pipes for the process's whole life and must not hold virtual-thread carriers. */
        void startReading() {
            Thread.ofPlatform().daemon().name("dsh-worker-out").start(() -> readLines(process.getInputStream()));
            Thread.ofPlatform().daemon().name("dsh-worker-err").start(() -> drain(process.getErrorStream()));
        }

        String sign(String envelopeJson) { return io.dsh.runtime.contract.ExecutionEnvelope.sign(key.getEncoded(), envelopeJson); }

        String stderrTail() { synchronized (stderr) { return stderr.toString(); } }

        int exitCode() {
            try { return process.waitFor(2, TimeUnit.SECONDS) ? process.exitValue() : -1; }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); return -1; }
        }

        void kill(String reason) {
            LOG.log(System.Logger.Level.WARNING, "Worker {0} killed: it {1}", process.pid(), reason);
            process.destroyForcibly();
        }

        /** Ends the process gracefully by closing its stdin after the pending writes; killed if that takes too long. */
        void retire() {
            write(null, true);
            Thread.ofVirtual().start(() -> {
                try { if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly(); }
                catch (InterruptedException e) { process.destroyForcibly(); }
            });
        }

        /**
         * Written off the invoking thread, in order (the handshake before any request): a Worker still warming up reads stdin
         * only when ready, and an invocation's deadline must still apply if it never does. A null line only closes stdin.
         */
        void write(String line, boolean close) {
            synchronized (writes) {
                writes.addLast(new Write(line, close));
                if (writing) return;
                writing = true;
            }
            Thread.ofVirtual().start(() -> {
                while (true) {
                    Write next;
                    synchronized (writes) {
                        next = writes.pollFirst();
                        if (next == null) { writing = false; return; }
                    }
                    try {
                        if (next.line() != null) {
                            stdin.write((next.line() + "\n").getBytes(StandardCharsets.UTF_8));
                            stdin.flush();
                        }
                        if (next.close()) stdin.close();
                    } catch (Exception ignored) { /* A Worker that exits closes the pipe; its invocations see the end of its output. */ }
                }
            });
        }

        /** A line goes to the invocation it names; a ready line marks the process ready; anything unroutable kills it. */
        private void route(String line) {
            if (line.startsWith(READY)) { markReady(this); return; }
            // The protocol only has JSON object lines; anything else is JVM noise.
            if (!line.startsWith("{")) return;
            String target = keyOf.apply(line);
            var execution = target == null ? null : executions.get(target);
            if (execution == null) { kill("sent output for no running invocation"); return; }
            execution.lines.add(line);
        }

        private void readLines(InputStream in) {
            var line = new ByteArrayOutputStream();
            try (in) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) >= 0) {
                    for (int i = 0; i < n; i++) {
                        if (buffer[i] != '\n') {
                            if (line.size() >= MAX_OUTPUT_BYTES) { kill("exceeded the output line limit"); return; }
                            line.write(buffer[i]);
                            continue;
                        }
                        route(line.toString(StandardCharsets.UTF_8));
                        line.reset();
                    }
                }
            } catch (Exception ignored) {
                // Process termination closes the stream.
            } finally {
                died(this);
            }
        }

        private void drain(InputStream in) {
            byte[] buffer = new byte[8192];
            try (in) {
                int n;
                while ((n = in.read(buffer)) >= 0) synchronized (stderr) {
                    stderr.append(new String(buffer, 0, n, StandardCharsets.UTF_8));
                    if (stderr.length() > MAX_DIAGNOSTIC_CHARS) stderr.delete(0, stderr.length() - MAX_DIAGNOSTIC_CHARS);
                }
            } catch (Exception ignored) {
                // Process termination closes the stream.
            }
        }
    }
}
