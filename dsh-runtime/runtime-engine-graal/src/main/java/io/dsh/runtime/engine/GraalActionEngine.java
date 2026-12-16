package io.dsh.runtime.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.EnvironmentAccess;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.SandboxPolicy;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** P0 synchronous ESM executor. No fallback to a weaker sandbox is permitted. */
public final class GraalActionEngine {
    // Built once: a shared isolate parses each host script once and reuses that code in every context.
    private static final Source BOOTSTRAP = hostScript("bootstrap.js");
    private static final Source PARSER = hostScript("vendor/acorn-8.15.0.js");
    private static final Source SYNC_GUARD = hostScript("sync-guard.js");
    private static final Pattern SOURCE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/-]{0,127}\\.mjs");
    private static final Pattern MARKER = Pattern.compile("\\[DSH_[A-Z_]+\\]\\s*");
    private static final Pattern AT = Pattern.compile("\\s*@(\\d{1,7}):(\\d{1,7})");
    private static final int MAX_DETAIL = 500;

    private Prepared prepared;
    private final boolean sourceChecked;
    private final SharedIsolate isolate;
    private boolean sourceVerified;

    public GraalActionEngine() { this(null, false, null); }

    /** Uses {@code prepared} for the first execution with the limits it was built for; every other execution builds its own sandbox. */
    public GraalActionEngine(Prepared prepared) { this(prepared, false, null); }

    public GraalActionEngine(Prepared prepared, boolean sourceChecked) { this(prepared, sourceChecked, null); }

    /**
     * @param sourceChecked the trusted caller attests that the modules this engine runs already passed the synchronous-code
     *                      check (by content hash); parsing is skipped, the sandbox hardening still runs
     * @param isolate       where sandboxes this engine builds itself are created; null gives each its own isolate
     */
    public GraalActionEngine(Prepared prepared, boolean sourceChecked, SharedIsolate isolate) {
        this.prepared = prepared; this.sourceChecked = sourceChecked; this.isolate = isolate;
    }

    /** The last execution parsed its module and found it synchronous; true even when the function failed afterwards. */
    public boolean sourceVerified() { return sourceVerified; }

    /** Parse and inspect a module without evaluating it, with no host capabilities or business execution budget. */
    public void validateSource(String module, String sourceName) {
        var limits = ExecutionLimits.sourceValidation();
        if (sourceName == null || !SOURCE_NAME.matcher(sourceName).matches() || sourceName.contains(".."))
            throw new IllegalArgumentException("Invalid module source name");
        checkSize(module, limits.maxSourceBytes(), ExecutionFailure.Code.INVALID_MODULE);
        var expired = new AtomicBoolean();
        var current = new AtomicReference<Context>();
        var timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("graal-validation-deadline").factory());
        var deadline = timer.schedule(() -> {
            expired.set(true);
            Context active = current.get();
            if (active != null) active.close(true);
        }, limits.wallTimeMillis(), TimeUnit.MILLISECONDS);
        try (var sandbox = new Prepared(limits, isolate)) {
            current.set(sandbox.context);
            if (expired.get()) throw new ExecutionFailure(ExecutionFailure.Code.DEADLINE_EXCEEDED, "Source validation deadline exceeded");
            sandbox.context.eval(PARSER);
            sandbox.context.eval(SYNC_GUARD).execute(module, false);
            if (expired.get()) throw new ExecutionFailure(ExecutionFailure.Code.DEADLINE_EXCEEDED, "Source validation deadline exceeded");
        } catch (PolyglotException e) {
            throw failure(e, expired.get(), null, null, sourceName, true);
        } finally {
            current.set(null);
            deadline.cancel(false);
            timer.shutdownNow();
        }
    }

    /**
     * Builds a sandbox ahead of the request it will serve: a fresh UNTRUSTED context in its own isolate, with the sync guard
     * and the bootstrap evaluated. The parser (acorn) is evaluated only when an execution has to check a module that was
     * not checked before, so a context for an already checked source costs no parser load. No guest code has run in it,
     * and it serves at most one execution.
     */
    public static Prepared prepare(ExecutionLimits limits) { return prepare(limits, null); }

    /** {@link #prepare(ExecutionLimits)} with the context created in {@code isolate} when it fits the limits. */
    public static Prepared prepare(ExecutionLimits limits, SharedIsolate isolate) {
        PasswordCrypto.prepare();
        var sandbox = new Prepared(Objects.requireNonNull(limits), isolate);
        try { sandbox.load(false); return sandbox; }
        catch (RuntimeException e) { sandbox.close(); throw e; }
    }

    /** {@link #isolate(ExecutionLimits, int)} for one execution at a time. */
    public static SharedIsolate isolate(ExecutionLimits limits) { return isolate(limits, 1); }

    /**
     * One UNTRUSTED isolate for the contexts that one long-lived Worker process creates, a fresh context per invocation,
     * up to {@code slots} of them executing at once on their own threads. Code that Truffle compiles inside an isolate is
     * not released when the isolate closes, so an isolate per invocation grows the process by megabytes each time; contexts
     * of one isolate compile each script once and reuse it. The contexts of every tenant, application and environment the
     * Worker serves share the isolate (decision D2, docs/m5-capacity.md): no guest value or global survives its context,
     * and the isolate keeps all of them apart from the host JVM. Its memory budget is at least the per-call isolate budget
     * and grows with the slots, since every executing context may use its own heap budget at the same time.
     */
    public static SharedIsolate isolate(ExecutionLimits limits, int slots) {
        Objects.requireNonNull(limits);
        if (slots < 1 || slots > 64) throw new IllegalArgumentException("1..64 slots");
        return new SharedIsolate(Math.max(limits.isolateMegabytes(), 128 + slots * (limits.heapMegabytes() + 16)));
    }

    public static final class SharedIsolate implements AutoCloseable {
        private final Engine engine;
        private final int megabytes;

        private SharedIsolate(int megabytes) {
            this.megabytes = megabytes;
            this.engine = Engine.newBuilder("js")
                    .sandbox(SandboxPolicy.UNTRUSTED)
                    .option("engine.SpawnIsolate", "true")
                    .option("engine.MaxIsolateMemory", megabytes + "MB")
                    .in(InputStream.nullInputStream()).out(OutputStream.nullOutputStream()).err(OutputStream.nullOutputStream())
                    .build();
        }

        /**
         * Its memory budget is an isolate setting, other limits are set per context: a context fits when the isolate has at
         * least the budget its limits ask for.
         */
        boolean fits(ExecutionLimits limits) { return limits.isolateMegabytes() <= megabytes && limits.heapMegabytes() < megabytes; }

        /** The isolate's memory budget (tests and diagnostics). */
        public int megabytes() { return megabytes; }

        /** Closes the isolate and any context still open in it. */
        @Override public void close() { engine.close(true); }
    }

    public ExecutionResult execute(String module, JsonNode input, ExecutionIdentity identity, ExecutionLimits limits) {
        return execute(module, input, identity, limits, ignored -> { });
    }

    public ExecutionResult execute(String module, JsonNode input, ExecutionIdentity identity,
                                   ExecutionLimits limits, Consumer<JsonNode> logSink) {
        return execute(module, input, identity, limits, logSink, HostCapability.NONE);
    }

    public ExecutionResult execute(String module, JsonNode input, ExecutionIdentity identity,
                                   ExecutionLimits limits, Consumer<JsonNode> logSink, HostCapability capability) {
        return execute(module, "action.mjs", input, identity, limits, logSink, capability);
    }

    public ExecutionResult execute(String module, String sourceName, JsonNode input, ExecutionIdentity identity,
                                   ExecutionLimits limits, Consumer<JsonNode> logSink, HostCapability capability) {
        return execute(module, sourceName, input, identity, java.time.ZoneOffset.UTC, limits, logSink, capability);
    }

    /**
     * @param sourceName application-relative module name used for diagnostics, e.g. {@code functions/createOrder.mjs}
     * @param zone trusted tenant time zone for {@code ctx.time}
     */
    public ExecutionResult execute(String module, String sourceName, JsonNode input, ExecutionIdentity identity,
                                   java.time.ZoneId zone, ExecutionLimits limits, Consumer<JsonNode> logSink, HostCapability capability) {
        Objects.requireNonNull(module); Objects.requireNonNull(identity); Objects.requireNonNull(limits);
        if (sourceName == null || !SOURCE_NAME.matcher(sourceName).matches() || sourceName.contains(".."))
            throw new IllegalArgumentException("Invalid module source name");
        checkSize(module, limits.maxSourceBytes(), ExecutionFailure.Code.INVALID_MODULE);
        String inputJson = JsonCodec.stringify(input);
        checkSize(inputJson, limits.maxInputBytes(), ExecutionFailure.Code.INVALID_INPUT);
        // Also validates depth and duplicate-free JSON at the host boundary.
        JsonCodec.parse(inputJson);
        var bridge = new HostBridge(limits, logSink, capability, Objects.requireNonNull(zone));
        var expired = new AtomicBoolean();
        var current = new AtomicReference<Context>();
        var timer = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("graal-deadline").factory());
        var deadline = timer.schedule(() -> {
            expired.set(true);
            Context active = current.get();
            if (active != null) active.close(true);
        }, limits.wallTimeMillis(), TimeUnit.MILLISECONDS);
        Prepared sandbox = null;
        sourceVerified = false;
        try {
            sandbox = take(limits);
            try (var open = sandbox) {
                Context context = open.context;
                BoundedOutput output = open.output;
                current.set(context);
                try {
                    if (expired.get()) throw new ExecutionFailure(ExecutionFailure.Code.DEADLINE_EXCEEDED, "Action deadline exceeded");
                    // Parsing is inside the same restricted isolate and consumes the same quotas.
                    open.load(!sourceChecked);
                    open.guard.execute(module, sourceChecked);
                    sourceVerified = !sourceChecked;
                    Value runner = open.bootstrap.execute(bridge, JsonCodec.stringify(identity), inputJson,
                            limits.maxResultBytes(), sourceName);
                    Source source = Source.newBuilder("js", module, sourceName)
                            .mimeType("application/javascript+module").buildLiteral();
                    Value exports = context.eval(source);
                    if (!exports.hasMember("default") || !exports.getMember("default").canExecute()) {
                        throw new ExecutionFailure(ExecutionFailure.Code.INVALID_MODULE, "Module must export a default function", null,
                                "模块必须 export default 一个同步函数", null);
                    }
                    String json = runner.execute(exports.getMember("default")).asString();
                    if (expired.get()) throw new ExecutionFailure(ExecutionFailure.Code.DEADLINE_EXCEEDED, "Action deadline exceeded");
                    if (bridge.limitExceeded() || output.exceeded()) throw new ExecutionFailure(ExecutionFailure.Code.RESOURCE_LIMIT, "Action resource limit exceeded");
                    checkSize(json, limits.maxResultBytes(), ExecutionFailure.Code.RESOURCE_LIMIT);
                    return new ExecutionResult(JsonCodec.parse(json), bridge.logs());
                } catch (PolyglotException e) {
                    // Map while the context is still open so guest frames can be inspected.
                    throw failure(e, expired.get(), bridge, output, sourceName, true);
                }
            }
        } catch (PolyglotException e) {
            throw failure(e, expired.get(), bridge, sandbox == null ? null : sandbox.output, sourceName, false);
        } catch (ExecutionFailure e) { throw e;
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            if (expired.get()) throw new ExecutionFailure(ExecutionFailure.Code.DEADLINE_EXCEEDED, "Action deadline exceeded", e);
            throw new ExecutionFailure(ExecutionFailure.Code.SANDBOX_UNAVAILABLE, "Required UNTRUSTED isolate is unavailable", e);
        } finally {
            current.set(null);
            deadline.cancel(false);
            timer.shutdownNow();
        }
    }

    private static ExecutionFailure failure(PolyglotException e, boolean expired, HostBridge bridge, BoundedOutput output,
                                            String sourceName, boolean inspect) {
        String message = String.valueOf(e.getMessage());
        if (expired) return new ExecutionFailure(ExecutionFailure.Code.DEADLINE_EXCEEDED, "Action deadline exceeded", e);
        if (e.isResourceExhausted() || (bridge != null && bridge.limitExceeded()) || (output != null && output.exceeded()) || message.contains("[DSH_RESULT_LIMIT]"))
            return new ExecutionFailure(ExecutionFailure.Code.RESOURCE_LIMIT, "Action resource limit exceeded", e);
        if (e.isCancelled()) return new ExecutionFailure(ExecutionFailure.Code.DEADLINE_EXCEEDED, "Action deadline exceeded", e);
        // Host exception text is never a guest diagnostic.
        String detail = e.isHostException() ? null : detail(message);
        var location = inspect ? locate(e, message, sourceName) : null;
        if (message.contains("[DSH_INVALID_RESULT]"))
            return new ExecutionFailure(ExecutionFailure.Code.INVALID_RESULT, "Action must return synchronous plain JSON", e, detail, location);
        if (e.isSyntaxError() || message.contains("[DSH_INVALID_MODULE]"))
            return new ExecutionFailure(ExecutionFailure.Code.INVALID_MODULE, "Invalid ESM module", e, detail, location);
        return new ExecutionFailure(ExecutionFailure.Code.SCRIPT_ERROR, "Action execution failed", e, detail, location);
    }

    private static String detail(String message) {
        boolean guard = MARKER.matcher(message).find();
        String text = AT.matcher(MARKER.matcher(message).replaceAll("")).replaceAll("").strip();
        // Guard errors are host-generated; drop the generic JS "Error:" prefix but keep e.g. "TypeError:" for guest errors.
        if (guard && text.startsWith("Error:")) text = text.substring(6).strip();
        if (text.isEmpty()) return null;
        return text.length() > MAX_DETAIL ? text.substring(0, MAX_DETAIL) : text;
    }

    private static ExecutionFailure.Location locate(PolyglotException e, String message, String sourceName) {
        try {
            var marker = AT.matcher(message);
            if (marker.find()) return new ExecutionFailure.Location(sourceName, Integer.parseInt(marker.group(1)), Integer.parseInt(marker.group(2)));
            for (var frame : e.getPolyglotStackTrace()) {
                var section = frame.getSourceLocation();
                if (frame.isGuestFrame() && section != null && section.isAvailable() && sourceName.equals(section.getSource().getName()))
                    return new ExecutionFailure.Location(sourceName, section.getStartLine(), section.getStartColumn());
            }
            var section = e.getSourceLocation();
            if (section != null && section.isAvailable() && sourceName.equals(section.getSource().getName()))
                return new ExecutionFailure.Location(sourceName, section.getStartLine(), section.getStartColumn());
        } catch (RuntimeException ignored) {
            // Diagnostics are best effort and must not change the failure code.
        }
        return null;
    }

    /** The prepared sandbox when it was built for these limits (the wall-clock deadline is enforced outside the isolate), else a new one. */
    private Prepared take(ExecutionLimits limits) {
        Prepared ready = prepared;
        prepared = null;
        if (ready != null) {
            if (ready.limits.withWallTimeMillis(limits.wallTimeMillis()).equals(limits)) return ready;
            ready.close();
        }
        return new Prepared(limits, isolate);
    }

    /**
     * One UNTRUSTED context, in its own isolate or in a shared one, with its bounded guest output. {@link #load} evaluates
     * the parser, the sync guard and the bootstrap; all three only define values, so no guest code has run until an
     * execution passes the module to them.
     */
    public static final class Prepared implements AutoCloseable {
        private final ExecutionLimits limits;
        private final BoundedOutput output;
        private final Context context;
        private Value guard;
        private Value bootstrap;
        private boolean parser;
        private boolean closed;

        private Prepared(ExecutionLimits limits, SharedIsolate isolate) {
            this.limits = limits;
            this.output = new BoundedOutput(limits.maxLogBytes());
            this.context = newContext(limits, output, isolate != null && isolate.fits(limits) ? isolate : null);
        }

        /** {@code withParser}: also evaluate acorn, needed only to check a module that has not been checked before. */
        private void load(boolean withParser) {
            if (withParser && !parser) { context.eval(PARSER); parser = true; }
            if (guard != null) return;
            guard = context.eval(SYNC_GUARD);
            bootstrap = context.eval(BOOTSTRAP);
        }

        /** Idempotent: a Worker closes its prepared sandbox whether or not an execution already used it. */
        @Override public void close() {
            if (closed) return;
            closed = true;
            context.close();
        }
    }

    private static Context newContext(ExecutionLimits limits, BoundedOutput output, SharedIsolate isolate) {
        var builder = Context.newBuilder("js").sandbox(SandboxPolicy.UNTRUSTED);
        if (isolate != null) builder.engine(isolate.engine);
        else builder.spawnIsolate(true).option("engine.MaxIsolateMemory", limits.isolateMegabytes() + "MB");
        return builder
                .allowHostAccess(HostAccess.UNTRUSTED)
                .allowHostClassLookup(null)
                .allowHostClassLoading(false)
                .allowIO(IOAccess.NONE)
                .allowNativeAccess(false)
                .allowCreateThread(false)
                .allowCreateProcess(false)
                .allowEnvironmentAccess(EnvironmentAccess.NONE)
                .allowPolyglotAccess(PolyglotAccess.NONE)
                .allowValueSharing(false)
                .allowInnerContextOptions(false)
                .useSystemExit(false)
                .in(InputStream.nullInputStream()).out(output).err(output)
                .option("js.esm-eval-returns-exports", "true")
                .option("js.allow-eval", "false")
                .option("sandbox.MaxHeapMemory", limits.heapMegabytes() + "MB")
                .option("sandbox.MaxCPUTime", limits.cpuTimeMillis() + "ms")
                .option("sandbox.MaxStatements", Long.toString(limits.maxStatements()))
                .option("sandbox.MaxThreads", "1")
                .option("sandbox.MaxASTDepth", "128")
                .option("sandbox.MaxStackFrames", "128")
                .option("sandbox.MaxOutputStreamSize", limits.maxLogBytes() + "B")
                .option("sandbox.MaxErrorStreamSize", limits.maxLogBytes() + "B")
                .build();
    }

    private static void checkSize(String text, int maximum, ExecutionFailure.Code code) {
        if (text.getBytes(StandardCharsets.UTF_8).length > maximum) throw new ExecutionFailure(code, "Payload size limit exceeded");
    }
    private static Source hostScript(String name) {
        try (InputStream source = GraalActionEngine.class.getResourceAsStream(name)) {
            if (source == null) throw new IllegalStateException("Missing engine resource: " + name);
            return Source.newBuilder("js", new String(source.readAllBytes(), StandardCharsets.UTF_8), name).buildLiteral();
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }
}
