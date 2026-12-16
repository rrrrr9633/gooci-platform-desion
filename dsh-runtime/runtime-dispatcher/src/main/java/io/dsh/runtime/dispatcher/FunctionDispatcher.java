package io.dsh.runtime.dispatcher;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.AppModel.*;
import io.dsh.runtime.contract.DataModel.Environment;
import io.dsh.runtime.control.AppRevisionService;
import io.dsh.runtime.migration.DataResourceService;
import io.dsh.runtime.migration.SchemaService;
import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.persistence.DataAccess;
import io.dsh.runtime.persistence.DataJson;
import io.dsh.runtime.sdk.FunctionRunner.Outcome;
import io.dsh.runtime.sdk.InvocationHost;
import io.dsh.runtime.sdk.InvocationJournal.Diagnostic;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Function runs: development runs for the developer and prod calls for a publish link (DSH service identity only).
 * Authorizes the caller, takes a database concurrency permit (waiting at most the configured queue time, tenants served
 * fairly), resolves the registered revision, signs an execution envelope and runs it in a free slot of the
 * {@link WorkerPool}: Worker processes are not bound to a tenant or application, and every invocation gets a fresh
 * context in its process's shared isolate. Only registered revisions run; there is no endpoint that accepts source code
 * to execute. The platform has no end-user identity: functions see the application data, nothing about a caller.
 * <p>
 * The dispatcher is the invocation's data proxy: the Worker holds no credential, and each of its capability calls is
 * executed here by an {@link InvocationHost} on the invoking thread, which also decides commit or rollback.
 */
public final class FunctionDispatcher {
    private static final System.Logger LOG = System.getLogger(FunctionDispatcher.class.getName());
    private static final long ENVELOPE_TTL_MS = 30_000;
    /** How long past the deadline a reply may take before the pool kills the Worker as stuck. */
    private static final long BACKSTOP_MS = 5_000;
    private static final int MAX_INPUT_BYTES = 64 * 1024;
    /** The sandbox bounds capability payloads to 64 KiB of UTF-8; a longer string did not come from it. */
    private static final int MAX_CALL_PAYLOAD = 64 * 1024;
    /** Worker output may nest as deeply as guest results (64); accept a little more for the response wrapper. */
    private static final ObjectMapper OUTPUT = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(80).maxStringLength(WorkerPool.MAX_OUTPUT_BYTES).build())
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final AppRevisionService revisions;
    private final DataResourceService data;
    private final DispatchProperties properties;
    private final WorkerPool pool;
    public FunctionDispatcher(AppRevisionService revisions, DataResourceService data, DispatchProperties properties, WorkerPool pool) {
        this.revisions = revisions; this.data = data; this.properties = properties;
        // Every running call holds a database concurrency permit, so the slots only need to cover the permits.
        int permits = data.gate().settings().permits(), slots = properties.workerSlots();
        int workers = properties.workers() != null && properties.workers() > 0 ? properties.workers() : Math.max(1, (permits + slots - 1) / slots);
        if (workers * slots < permits)
            LOG.log(System.Logger.Level.WARNING, "Worker slots ({0} processes x {1}) are fewer than the database concurrency ({2}): "
                    + "calls beyond them wait for a free slot while holding their permit", workers, slots, permits);
        this.pool = Objects.requireNonNull(pool);
    }

    /** Strict request body: an unknown field such as a stale {@code actAs} is an error, not silently ignored. */
    public static RunRequest parse(String body) { return SchemaService.strict(body, RunRequest.class); }
    /** Strict publish-link call body: only {@code input}; prod calls never dry-run or seed. */
    public static CallRequest parseCall(String body) { return SchemaService.strict(body, CallRequest.class); }

    public Map<String, Object> runDev(RequestActor actor, UUID tenant, UUID app, String function, RunRequest request) {
        long started = System.nanoTime();
        if (request == null) throw invalid("请求体为空", "body");
        var executable = revisions.executable(actor, tenant, app, "dev", function);
        String inputJson = DataJson.write(request.input() == null ? Map.of() : request.input());
        if (inputJson.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES) throw invalid("input 不能超过 64 KiB", "input");
        boolean dryRun = request.dryRun() == null || request.dryRun();
        Map<String, List<Map<String, Object>>> seed = null;
        if (request.seed() != null && !request.seed().isEmpty()) {
            if (!dryRun) throw invalid("seed 只能用于试运行（dryRun: true）", "seed");
            int rows = request.seed().values().stream().mapToInt(list -> list == null ? 0 : list.size()).sum();
            if (request.seed().size() > 16 || rows > 50 || request.seed().values().stream().anyMatch(java.util.Objects::isNull))
                throw invalid("seed 最多 16 个实体、共 50 行", "seed");
            if (DataJson.write(request.seed()).getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES) throw invalid("seed 不能超过 64 KiB", "seed");
            seed = request.seed();
        }
        var access = data.executionAccess(actor, tenant, app, Environment.dev);
        return execute(tenant, app, "dev", "dev", executable, inputJson, seed, dryRun, access, started);
    }

    /**
     * A prod call for a publish link: the published revision, committed, channel {@code publish}. Only the outcome
     * leaves the platform: the result, or the error code with the {@code ctx.fail} message for business failures, and
     * the execution ID. Diagnostics (logs, trace, locations) are not returned to the link.
     */
    public Map<String, Object> callPublished(RequestActor actor, UUID tenant, UUID app, String function, CallRequest request) {
        long started = System.nanoTime();
        if (request == null) throw invalid("请求体为空", "body");
        var executable = revisions.executablePublished(actor, tenant, app, function);
        String inputJson = DataJson.write(request.input() == null ? Map.of() : request.input());
        if (inputJson.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES) throw invalid("input 不能超过 64 KiB", "input");
        var access = data.publishAccess(actor, tenant, app);
        var full = execute(tenant, app, "prod", "publish", executable, inputJson, null, false, access, started);
        var out = new LinkedHashMap<String, Object>();
        out.put("executionId", full.get("executionId"));
        out.put("status", full.get("status"));
        if ("SUCCEEDED".equals(full.get("status"))) out.put("result", full.get("result"));
        else {
            var error = full.get("error") instanceof Map<?, ?> m ? m : Map.of();
            String category = error.get("category") instanceof String c ? c : "PLATFORM";
            String code = error.get("code") instanceof String c ? c : "FAILED";
            var safe = new LinkedHashMap<String, Object>();
            safe.put("category", category); safe.put("code", code);
            safe.put("message", "BUSINESS".equals(category) && error.get("message") instanceof String m ? m : switch (category) {
                case "DATA" -> "数据操作失败"; case "LIMIT" -> "函数执行超出限制，请稍后重试"; default -> "函数执行失败";
            });
            out.put("error", safe);
            LOG.log(System.Logger.Level.INFO, "Publish call failed: execution={0} function={1} category={2} code={3}",
                    full.get("executionId"), function, category, code);
        }
        return out;
    }

    private Map<String, Object> execute(UUID tenant, UUID app, String environment, String channel, ExecutableFunction executable, String inputJson,
                                        Map<String, List<Map<String, Object>>> seed, boolean dryRun, DataAccess access, long started) {
        var response = new LinkedHashMap<String, Object>();
        UUID executionId = UUID.randomUUID();
        response.put("executionId", executionId.toString());
        response.put("function", executable.name());
        response.put("revisionId", executable.revisionId().toString());
        // Waits at most the queue time from the request's arrival; there is no per-tenant or per-application cap.
        try (var permit = data.gate().enter(tenant, started)) {
            String sourceName = "functions/" + executable.name() + ".mjs";
            try (var host = new InvocationHost((a, timeout) -> data.admittedSession(a, false, timeout), access, sourceName, dryRun, seed,
                    properties.deadlineMs())) {
                var timing = new LinkedHashMap<String, Object>();
                timing.put("queueMs", permit.queuedMillis());
                var outcome = host.begin();
                Map<?, ?> output = null;
                if (outcome == null) {
                    long now = System.currentTimeMillis();
                    String sourceSha = sha256(executable.source());
                    var envelope = new ExecutionEnvelope(executionId, tenant, app, environment, executable.revisionId(), executable.name(),
                            sourceName, sourceSha, sha256(inputJson), null, channel, properties.timezone(), dryRun, properties.deadlineMs(),
                            now, now + ENVELOPE_TTL_MS, true); // AppRevisionService requires the persisted, current-rule validation.
                    String envelopeJson = DataJson.write(envelope);
                    var calls = new Calls(executionId, host);
                    // Signed for the Worker the pool picks, with that Worker's own key. The Worker cancels the guest at the
                    // deadline itself; the pool's backstop beyond it only catches a stuck process.
                    var result = pool.launch(executionId.toString(), signer -> DataJson.write(new WorkerDispatch.Request(envelopeJson,
                                    signer.sign(envelopeJson), executable.source(), inputJson, null)), properties.deadlineMs() + BACKSTOP_MS,
                            FunctionDispatcher::retiring, calls::answer);
                    output = result.timedOut() ? null : reply(result.stdout(), executionId);
                    outcome = outcome(host, result, output, executionId, dryRun);
                    if (output != null && output.get("timing") instanceof Map<?, ?> worker)
                        worker.forEach((key, value) -> { if (key instanceof String k) timing.put(k, value); });
                    timing.put("workerStart", result.start());
                    timing.put("workerMs", result.elapsedMs());
                }
                // Plain maps and lists: the HTTP layer serializes with its own JSON library, not with these JSON nodes.
                response.put("status", outcome.status());
                response.put("dryRun", outcome.dryRun());
                if (outcome.succeeded()) response.put("result", DataJson.MAPPER.convertValue(outcome.result(), Object.class));
                response.put("logs", DataJson.MAPPER.convertValue(outcome.logs(), List.class));
                response.put("trace", DataJson.MAPPER.convertValue(outcome.trace(), List.class));
                if (outcome.error() != null) response.put("error", DataJson.MAPPER.convertValue(outcome.error(), Map.class));
                timing.put("totalMs", elapsed(started));
                response.put("timing", timing);
                return response;
            }
        }
    }

    /**
     * Capability calls of one Worker invocation, answered by its {@link InvocationHost}. The Worker is untrusted: a call
     * for another execution, out of sequence or malformed ends it.
     */
    private static final class Calls {
        private final String executionId;
        private final InvocationHost host;
        private long seq;
        Calls(UUID executionId, InvocationHost host) { this.executionId = executionId.toString(); this.host = host; }

        String answer(String line) {
            try {
                var call = OUTPUT.readValue(line, WorkerDispatch.CallLine.class).call();
                if (call == null || !executionId.equals(call.executionId()) || call.seq() != seq + 1 || call.operation() == null
                        || !call.operation().matches("[a-z][A-Za-z.]{0,31}") || call.payload() == null
                        || call.payload().length() > MAX_CALL_PAYLOAD) return null;
                seq = call.seq();
                return DataJson.write(new WorkerDispatch.AnswerLine(new WorkerDispatch.Answer(executionId, seq, host.call(call.operation(), call.payload()))));
            } catch (Exception e) {
                LOG.log(System.Logger.Level.WARNING, "Worker capability call rejected: execution={0} reason={1}", executionId, e.getClass().getSimpleName());
                return null;
            }
        }
    }

    /**
     * The invocation outcome from the Worker's reply: the guest's own result or failure, combined by the host with the
     * latched data and business failures, then committed or rolled back. No reply: the transaction rolls back.
     */
    private Outcome outcome(InvocationHost host, WorkerPool.Result result, Map<?, ?> output, UUID executionId, boolean dryRun) {
        if (result.timedOut())
            return new Outcome("FAILED", dryRun, null, List.of(), host.trace(),
                    diagnostic("LIMIT", "DEADLINE_EXCEEDED", "Worker 超时被终止", "检查死循环或减少数据操作；未提交的事务已回滚"), result.elapsedMs());
        if (output == null || rejected(output) || !(output.get("guest") instanceof String guest)) {
            LOG.log(System.Logger.Level.WARNING, "Worker failed: execution={0} exit={1} stdoutBytes={2} stderr={3}",
                    executionId, result.exitCode(), result.stdout().length(), result.stderrTail());
            return new Outcome("FAILED", dryRun, null, List.of(), host.trace(),
                    diagnostic("PLATFORM", "WORKER_FAILED", "Worker 未返回有效结果", null), result.elapsedMs());
        }
        List<JsonNode> logs = new ArrayList<>();
        if (output.get("logs") instanceof List<?> list) for (Object log : list) logs.add(DataJson.MAPPER.valueToTree(log));
        long executeMs = output.get("timing") instanceof Map<?, ?> timing && timing.get("executeMs") instanceof Number n ? n.longValue() : result.elapsedMs();
        if ("RETURNED".equals(guest)) return host.succeeded(DataJson.MAPPER.valueToTree(output.get("result")), logs, executeMs);
        return host.guestFailed(guestDiagnostic(output.get("error")), null, logs, executeMs);
    }

    /**
     * The engine diagnostic a Worker reported. Business and data failures are only ever recorded by the host, so a Worker
     * claiming one (or sending anything malformed) is reported as a Worker failure.
     */
    private static Diagnostic guestDiagnostic(Object error) {
        try {
            var diagnostic = DataJson.MAPPER.convertValue(error, Diagnostic.class);
            if (diagnostic != null && diagnostic.category() != null && Set.of("SCRIPT", "MODULE", "INPUT", "LIMIT", "PLATFORM").contains(diagnostic.category())
                    && diagnostic.code() != null && diagnostic.code().matches("[A-Z][A-Z0-9_]{1,63}")
                    && (diagnostic.message() == null || diagnostic.message().length() <= 1000)
                    && (diagnostic.hint() == null || diagnostic.hint().length() <= 1000)) return diagnostic;
        } catch (IllegalArgumentException ignored) { /* reported below */ }
        return diagnostic("PLATFORM", "WORKER_FAILED", "Worker 未返回有效结果", null);
    }

    /** The reply line for this execution, or null. */
    private static Map<?, ?> reply(String line, UUID executionId) {
        try {
            var output = OUTPUT.readValue(line, Map.class);
            return executionId.toString().equals(output.get("executionId")) ? output : null;
        } catch (Exception e) { return null; }
    }

    /** The Worker refused the dispatch itself (signature, expiry, content or target): a platform failure, never a guest one. */
    private static boolean rejected(Map<?, ?> output) {
        return output.get("error") instanceof Map<?, ?> error && "PLATFORM".equals(error.get("category")) && "INVALID_DISPATCH".equals(error.get("code"));
    }

    /**
     * The Worker asked to be drained ({@code retiring}: a rejected dispatch, a platform failure, no shared isolate), or its
     * reply is not a valid one. Application failures and exceeded limits end only their own invocation.
     */
    private static boolean retiring(String line) {
        try {
            var output = OUTPUT.readValue(line, Map.class);
            return Boolean.TRUE.equals(output.get("retiring")) || rejected(output) || !(output.get("guest") instanceof String);
        } catch (Exception e) { return true; }
    }

    /** The execution a Worker line belongs to: {@code call.executionId} of a capability call, else its {@code executionId}. */
    static String executionIdOf(String line) {
        try {
            JsonNode node = OUTPUT.readTree(line);
            JsonNode call = node == null ? null : node.get("call");
            JsonNode id = node == null ? null : call != null ? call.get("executionId") : node.get("executionId");
            return id != null && id.isTextual() ? id.asText() : null;
        } catch (Exception e) { return null; }
    }

    private static Diagnostic diagnostic(String category, String code, String message, String hint) {
        return new Diagnostic(category, code, message, null, null, null, null, null, hint, null);
    }
    private static PlatformException invalid(String message, String field) {
        return new PlatformException(ErrorCode.VALIDATION_ERROR, message, Map.of("field", field, "rule", "run_request"));
    }
    private static String sha256(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static long elapsed(long started) { return (System.nanoTime() - started) / 1_000_000; }
}
