package io.dsh.runtime.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.engine.HostCapability;
import io.dsh.runtime.persistence.*;
import io.dsh.runtime.sdk.FunctionRunner.Outcome;
import io.dsh.runtime.sdk.InvocationJournal.Diagnostic;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The trusted half of one function invocation: guest host-capability calls (data operations, {@code ctx.tx},
 * {@code ctx.fail}, diagnostic locations), the transaction, and the outcome with its commit decision. It runs in the
 * trusted runtime process, the data proxy: a Worker only executes JavaScript, holds no credential or connection, and
 * forwards every capability call here. All calls of one invocation come from one thread.
 * <p>
 * The transaction starts with the first data operation (or the dev seed), so a function that touches no data never
 * takes a business connection. Commit happens only here, after the guest returned normally and no failure is latched;
 * a dry run always rolls back.
 */
public final class InvocationHost implements HostCapability, AutoCloseable {
    /** Opens the invocation's business transaction; {@code timeoutMillis} is what is left of the invocation deadline. */
    @FunctionalInterface
    public interface Sessions { BusinessSession open(DataAccess access, long timeoutMillis); }

    private final Sessions sessions;
    private final DataAccess access;
    private final String sourceName;
    private final boolean dryRun;
    private final Map<String, List<Map<String, Object>>> seed;
    private final long deadline;
    private final InvocationJournal journal = new InvocationJournal();
    private final InvocationCapability detached;
    private BusinessSession session;
    private InvocationCapability attached;
    /** A platform failure opening the transaction; the invocation fails with it. */
    private PlatformException unavailable;

    /**
     * @param access        the application environment's data capability, or null when it has no data binding
     * @param seed          rows inserted before the function in the same transaction (dry runs only), or null
     * @param timeoutMillis the invocation deadline; the transaction never outlives it
     */
    public InvocationHost(Sessions sessions, DataAccess access, String sourceName, boolean dryRun,
                          Map<String, List<Map<String, Object>>> seed, long timeoutMillis) {
        if (seed != null && !seed.isEmpty() && (!dryRun || access == null)) throw DataRules.invalid("Seed data requires a dry run with a data binding");
        this.sessions = sessions; this.access = access; this.sourceName = sourceName; this.dryRun = dryRun;
        this.seed = seed == null || seed.isEmpty() ? null : seed;
        this.deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(Math.min(5000, timeoutMillis));
        this.detached = new InvocationCapability(null, journal, sourceName);
    }

    /** Inserts the seed rows, if any; returns the failed outcome when a row is rejected (the function must not run), else null. */
    public Outcome begin() {
        if (seed == null) return null;
        long started = System.nanoTime();
        if (!open()) return failed(platform(unavailable), started);
        for (var entry : seed.entrySet()) for (var row : entry.getValue()) {
            long started0 = System.nanoTime();
            try { session.insert(entry.getKey(), row); }
            catch (PlatformException error) {
                journal.dataFailure("seed.insert", error);
                journal.trace("seed.insert", DataRules.echoable(entry.getKey()) ? entry.getKey() : null, null, elapsed(started0), error.code().name());
                return failed(journal.latched().withHint("检查测试用例 seed 中的数据"), started);
            }
            journal.trace("seed.insert", entry.getKey(), 1, elapsed(started0), null);
        }
        return null;
    }

    @Override public String call(String operation, String payload) {
        if (operation.equals("fail") || operation.equals("diag.location")) return (attached != null ? attached : detached).call(operation, payload);
        if (access == null || attached != null) return (attached != null ? attached : detached).call(operation, payload);
        if (!open()) {
            var reply = new LinkedHashMap<String, Object>();
            reply.put("ok", false); reply.put("code", unavailable.code().name()); reply.put("message", "业务数据库暂不可用");
            return DataJson.write(reply);
        }
        return attached.call(operation, payload);
    }

    /** The guest returned normally: commit (or roll back a dry run) unless a failure is latched. */
    public Outcome succeeded(JsonNode result, List<JsonNode> logs, long executeMs) {
        try {
            if (unavailable != null) return outcome("FAILED", null, logs, platform(unavailable), executeMs);
            var latched = journal.latched();
            if (latched != null) {
                // The guest caught the error and returned normally; the host state still forbids commit.
                return outcome("FAILED", null, logs, latched.withHint(latched.category().equals("DATA")
                        ? "该数据错误被函数捕获后继续执行，但事务已不可提交；修复首个错误或改用 ctx.fail(code, message)" : null), executeMs);
            }
            if (session != null) {
                if (dryRun) session.rollbackAfterSuccess(result); else session.commit(result);
            }
            return outcome("SUCCEEDED", result, logs, null, executeMs);
        } catch (PlatformException error) {
            var latched = journal.latched();
            return outcome("FAILED", null, logs, latched != null ? latched : platform(error), executeMs);
        }
    }

    /** The guest failed ({@code engine}: its diagnostic); a latched data or business failure explains it better. */
    public Outcome guestFailed(Diagnostic engine, InvocationJournal.Location location, List<JsonNode> logs, long executeMs) {
        if (unavailable != null) return outcome("FAILED", null, logs, platform(unavailable), executeMs);
        var latched = journal.latched();
        if (latched == null) return outcome("FAILED", null, logs, engine, executeMs);
        return outcome("FAILED", null, logs, latched.location() != null || location == null ? latched : latched.withLocation(location), executeMs);
    }

    /** The guest gave no outcome (the Worker failed or timed out): the transaction rolls back on close. */
    public List<InvocationJournal.TraceEntry> trace() { return journal.trace(); }

    @Override public void close() { if (session != null) session.close(); }

    private boolean open() {
        if (session != null) return true;
        if (unavailable != null) return false;
        long left = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        try {
            if (left < 1) throw new PlatformException(io.dsh.runtime.contract.ErrorCode.RESOURCE_LIMIT, "Transaction deadline exceeded");
            session = sessions.open(access, left);
        } catch (PlatformException error) { unavailable = error; return false; }
        // A business failure latched before the first data operation still forbids commit.
        if (journal.latched() != null) session.fail();
        attached = new InvocationCapability(session, journal, sourceName);
        return true;
    }

    private Outcome failed(Diagnostic error, long started) { return outcome("FAILED", null, List.of(), error, elapsed(started)); }
    private Outcome outcome(String status, JsonNode result, List<JsonNode> logs, Diagnostic error, long executeMs) {
        return new Outcome(status, dryRun, result, List.copyOf(logs), journal.trace(), error, executeMs);
    }

    static Diagnostic platform(PlatformException error) {
        return switch (error.code()) {
            case COMMIT_UNKNOWN -> new Diagnostic("PLATFORM", "COMMIT_UNKNOWN", "提交结果未知，不要盲目重试", null, null, null, null, null, null, null);
            case RESOURCE_LIMIT -> new Diagnostic("LIMIT", "RESOURCE_LIMIT", error.getMessage(), null, error.details().get("entity"), null,
                    error.details().get("rule"), null, error.details().get("hint"), null);
            case INTERNAL_ERROR -> new Diagnostic("PLATFORM", "DATA_UNAVAILABLE", "业务数据库连接不可用", null, null, null, null, null, null, null);
            default -> new Diagnostic("DATA", error.code().name(), error.getMessage(), null, error.details().get("entity"),
                    error.details().get("field"), error.details().get("rule"), null, error.details().get("hint"), null);
        };
    }

    private static long elapsed(long started) { return (System.nanoTime() - started) / 1_000_000; }
}
