package io.dsh.runtime.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class GraalActionEngineTest {
    private final GraalActionEngine engine = new GraalActionEngine();
    private final ExecutionIdentity identity = new ExecutionIdentity("tenant-a", "app-a", "dev", "invocation-a");
    private ExecutionResult run(String module) {
        return engine.execute(module, JsonCodec.parse("{\"name\":\"Ada\",\"tenantId\":\"attacker\"}"), identity, ExecutionLimits.defaults());
    }

    @Test void executesEsmWithJsonBridgeAndTrustedFrozenIdentity() {
        var result = run("""
            export default (ctx, input) => {
              ctx.log({hello: input.name});
              let frozen = false;
              try { ctx.identity.tenantId = input.tenantId; } catch (_) { frozen = true; }
              return {tenant: ctx.identity.tenantId, frozen, id: ctx.ids.uuid(), name: input.name};
            }
            """);
        assertEquals("tenant-a", result.result().get("tenant").asText());
        assertTrue(result.result().get("frozen").asBoolean());
        assertTrue(result.result().get("id").asText().matches("[0-9a-f-]{36}"));
        assertEquals("Ada", result.logs().getFirst().get("hello").asText());
    }

    @ParameterizedTest @ValueSource(strings = {
            "export default () => Java.type('java.lang.System').getenv()",
            "export default () => Polyglot.import('secret')",
            "export default () => require('node:fs').readFileSync('/etc/passwd')",
            "export default () => fetch('https://example.com')",
            "export default () => load('file:///etc/passwd')",
            "import secret from 'file:///etc/passwd'; export default () => secret",
            "import fs from 'node:fs'; export default () => fs",
            "import {x} from 'data:text/javascript,export const x=1'; export default () => x",
            "export default () => process.env",
            "export default (ctx) => ctx.log.getClass()"
    })
    void blocksHostIoNetworkAndModuleEscapes(String module) {
        var failure = assertThrows(ExecutionFailure.class, () -> run(module));
        assertNotEquals(ExecutionFailure.Code.SANDBOX_UNAVAILABLE, failure.code(), () -> String.valueOf(failure.getCause()));
    }

    @ParameterizedTest @ValueSource(strings = {
            "export default async () => ({ok: true})",
            "export default () => ({then: () => {}})",
            "export default () => undefined",
            "export default () => ({n: NaN})",
            "export default () => ({n: 1n})",
            "export default () => {const a = {}; a.a = a; return a;}",
            "export default () => ({get secret() {return 42;}})"
    })
    void rejectsNonJsonAndAsyncResults(String module) {
        assertEquals(ExecutionFailure.Code.INVALID_RESULT, assertThrows(ExecutionFailure.class, () -> run(module)).code());
    }

    @ParameterizedTest @ValueSource(strings = {
            "export default () => {Promise.reject(new Error('ignored')); return 1;}",
            "const hidden = async () => 1; export default () => 1",
            "export default () => {import('data:text/javascript,export default 1'); return 1;}",
            "export default () => eval('1')",
            "export default () => Function('return 1')()",
            "export default () => (function*(){}).constructor('yield 1')().next().value"
    })
    void rejectsAsyncSyntaxAndDynamicCodeGeneration(String module) {
        var failure = assertThrows(ExecutionFailure.class, () -> run(module));
        assertNotEquals(ExecutionFailure.Code.SANDBOX_UNAVAILABLE, failure.code());
    }

    @Test void removesComputedAccessToAsyncGlobalsBeforeModuleEvaluation() {
        assertTrue(run("export default () => ['Pro'+'mise','queueMicrotask','Atomics','SharedArrayBuffer'].every(k => globalThis[k] === undefined)").result().asBoolean());
    }

    @Test void createsFreshContextForEveryInvocation() {
        assertEquals(1, run("globalThis.counter = (globalThis.counter || 0) + 1; export default () => globalThis.counter").result().asInt());
        assertEquals(1, run("globalThis.counter = (globalThis.counter || 0) + 1; export default () => globalThis.counter").result().asInt());
    }

    @Test void enforcesLogBudgetEvenWhenGuestCatchesException() {
        var failure = assertThrows(ExecutionFailure.class, () -> run("export default (ctx) => {try {ctx.log('x'.repeat(9000));} catch (_) {} return 1;}"));
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, failure.code());
    }

    @Test void enforcesOutputAndResultLimits() {
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, assertThrows(ExecutionFailure.class,
                () -> run("export default () => 'x'.repeat(70000)")).code());
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, assertThrows(ExecutionFailure.class,
                () -> run("export default () => {print('x'.repeat(9000)); return 1;}")).code());
    }

    @Test void cancelsInfiniteLoop() {
        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> {
            var wallDeadline = new ExecutionLimits(1000, 10000, 32, 256, Long.MAX_VALUE, 262144, 65536, 65536, 8192, 64);
            var failure = assertThrows(ExecutionFailure.class, () -> engine.execute("export default () => {while(true) {}}",
                    JsonCodec.parse("null"), identity, wallDeadline));
            assertEquals(ExecutionFailure.Code.DEADLINE_EXCEEDED, failure.code());
        });
    }

    @Test void cpuQuotaCancelsExecutionBeforeWallDeadline() {
        var cpuQuota = new ExecutionLimits(10000, 50, 32, 256, Long.MAX_VALUE, 262144, 65536, 65536, 8192, 64);
        var failure = assertThrows(ExecutionFailure.class, () -> engine.execute("export default () => {while(true) {}}",
                JsonCodec.parse("null"), identity, cpuQuota));
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, failure.code());
    }

    @Test void limitsGuestHeap() {
        var limits = new ExecutionLimits(15000, 10000, 8, 256, 100_000_000, 262144, 65536, 65536, 8192, 64);
        var failure = assertThrows(ExecutionFailure.class, () -> engine.execute(
                "export default () => {const a=[]; for(let i=0;i<100;i++) a.push(new Array(100000).fill(i)); return 1;}",
                JsonCodec.parse("null"), identity, limits));
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, failure.code(), () -> String.valueOf(failure.getCause()));
    }
}
