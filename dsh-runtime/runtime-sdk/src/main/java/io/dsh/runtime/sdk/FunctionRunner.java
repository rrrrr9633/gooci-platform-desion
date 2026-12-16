package io.dsh.runtime.sdk;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.engine.*;
import io.dsh.runtime.persistence.*;
import io.dsh.runtime.sdk.InvocationJournal.Diagnostic;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Runs one application function. Never throws for application failures: every outcome, including business failures
 * caught and swallowed by guest code, is reported with a structured diagnostic.
 */
public final class FunctionRunner {
    /** {@code seed}: rows inserted before the function in the same transaction (tests; dry runs only). */
    public record Invocation(String source, String sourceName, JsonNode input, ExecutionIdentity identity, java.time.ZoneId zone,
                             ExecutionLimits limits, DataAccess access, boolean dryRun, Map<String, List<Map<String, Object>>> seed) {
        public Invocation {
            if (seed != null && !seed.isEmpty() && (!dryRun || access == null)) throw DataRules.invalid("Seed data requires a dry run with a data binding");
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Outcome(String status, boolean dryRun, JsonNode result, List<JsonNode> logs,
                          List<InvocationJournal.TraceEntry> trace, Diagnostic error, long executeMs) {
        public boolean succeeded() { return "SUCCEEDED".equals(status); }
    }

    private final ConnectionPools pools;
    private final GraalActionEngine engine;
    public FunctionRunner(ConnectionPools pools) { this(pools, new GraalActionEngine()); }
    /** {@code engine} may carry a sandbox prepared before the request arrived. */
    public FunctionRunner(ConnectionPools pools, GraalActionEngine engine) { this.pools = pools; this.engine = engine; }

    /**
     * Runs the sandbox and its trusted half ({@link InvocationHost}) in this process, e.g. for tests and tools. The
     * dispatcher runs the same {@link InvocationHost} in the API process with the sandbox in a Worker.
     */
    public Outcome run(Invocation invocation) {
        long started = System.nanoTime();
        var logs = new ArrayList<JsonNode>();
        DataAccess access = invocation.access();
        if (access != null && (!access.tenantId().toString().equals(invocation.identity().tenantId())
                || !access.appId().toString().equals(invocation.identity().appId())
                || !access.environment().name().equals(invocation.identity().environment())))
            throw DataRules.invalid("Execution identity does not match data capability");
        try (var host = new InvocationHost((a, timeout) -> new BusinessSession(pools, a, false, timeout), access, invocation.sourceName(),
                invocation.dryRun(), invocation.seed(), invocation.limits().wallTimeMillis())) {
            var seedFailure = host.begin();
            if (seedFailure != null) return seedFailure;
            ExecutionResult result;
            try {
                result = engine.execute(invocation.source(), invocation.sourceName(), invocation.input(),
                        invocation.identity(), invocation.zone(), invocation.limits(), log -> logs.add(log.deepCopy()), host);
            } catch (ExecutionFailure failure) {
                return host.guestFailed(engine(failure), location(failure), logs, elapsed(started));
            }
            return host.succeeded(result.result(), logs, elapsed(started));
        }
    }

    /** The guest position of an engine failure, if known. */
    public static InvocationJournal.Location location(ExecutionFailure failure) {
        var l = failure.location();
        return l == null ? null : new InvocationJournal.Location(l.file(), l.line(), l.column());
    }

    /** The diagnostic of an engine failure, shown to the developer. */
    public static Diagnostic engine(ExecutionFailure failure) {
        var l = failure.location();
        var location = l == null ? null : new InvocationJournal.Location(l.file(), l.line(), l.column());
        return switch (failure.code()) {
            case INVALID_MODULE -> new Diagnostic("MODULE", "INVALID_MODULE", or(failure.detail(), "模块无效"), null, null, null, null, null,
                    "只支持单文件同步 ESM：export default function (ctx, input) { ... }；不能 import 其他模块", location);
            case INVALID_RESULT -> new Diagnostic("SCRIPT", "INVALID_RESULT", or(failure.detail(), "函数必须同步返回普通 JSON 值"), null, null, null, null, null,
                    "不支持 async、await、Promise 和定时器；返回值只能是对象、数组、字符串、数字、布尔或 null", location);
            case SCRIPT_ERROR -> new Diagnostic("SCRIPT", "SCRIPT_ERROR", or(failure.detail(), "函数执行出错"), null, null, null, null, null, null, location);
            case INVALID_INPUT -> new Diagnostic("INPUT", "INVALID_INPUT", "输入不是有效的 JSON 或超出 64 KiB", null, null, null, null, null, null, null);
            case DEADLINE_EXCEEDED -> new Diagnostic("LIMIT", "DEADLINE_EXCEEDED", "函数执行超时", null, null, null, null, null,
                    "检查死循环，或减少数据操作次数", location);
            case RESOURCE_LIMIT -> new Diagnostic("LIMIT", "RESOURCE_LIMIT", "超出 CPU、内存、日志或结果大小限制", null, null, null, null, null,
                    "日志最多 64 条、8 KiB；结果最多 64 KiB", location);
            case SANDBOX_UNAVAILABLE -> new Diagnostic("PLATFORM", "SANDBOX_UNAVAILABLE", "执行沙箱不可用", null, null, null, null, null, null, null);
        };
    }

    private static String or(String value, String fallback) { return value == null || value.isBlank() ? fallback : value; }
    private static long elapsed(long started) { return (System.nanoTime() - started) / 1_000_000; }
}
