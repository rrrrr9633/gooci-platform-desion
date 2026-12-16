package io.dsh.runtime.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A sandbox prepared before its request behaves exactly like one built for it, and serves only one execution. */
class PreparedSandboxTest {
    private final ExecutionIdentity identity = new ExecutionIdentity("tenant-a", "app-a", "dev", "invocation-a");
    private static final String PROBE = """
            globalThis.counter = (globalThis.counter || 0) + 1;
            export default () => ({
              counter: globalThis.counter,
              hardened: ['Pro'+'mise', 'queueMicrotask', 'Atomics', 'SharedArrayBuffer', 'acorn'].every(k => globalThis[k] === undefined)
            })
            """;

    private ExecutionResult run(GraalActionEngine engine, String module, ExecutionLimits limits) {
        return engine.execute(module, JsonCodec.parse("null"), identity, limits);
    }

    @Test void servesOneExecutionWithTheSameHardening() {
        var engine = new GraalActionEngine(GraalActionEngine.prepare(ExecutionLimits.defaults()));
        var first = run(engine, PROBE, ExecutionLimits.defaults().withWallTimeMillis(3000)).result();
        assertEquals(1, first.get("counter").asInt());
        assertTrue(first.get("hardened").asBoolean());
        var second = run(engine, PROBE, ExecutionLimits.defaults()).result();
        assertEquals(1, second.get("counter").asInt(), "the second execution gets a fresh context");
        assertTrue(second.get("hardened").asBoolean());
    }

    @Test void checkedSourceSkipsTheParseButKeepsTheHardening() {
        var checked = new GraalActionEngine(GraalActionEngine.prepare(ExecutionLimits.defaults()), true);
        assertTrue(run(checked, PROBE, ExecutionLimits.defaults()).result().get("hardened").asBoolean());
        assertFalse(checked.sourceVerified());
        var fresh = new GraalActionEngine(null, true);
        assertTrue(run(fresh, PROBE, ExecutionLimits.defaults()).result().get("hardened").asBoolean(), "built without the parser");
        var unchecked = new GraalActionEngine(GraalActionEngine.prepare(ExecutionLimits.defaults()));
        run(unchecked, PROBE, ExecutionLimits.defaults());
        assertTrue(unchecked.sourceVerified());
        assertThrows(ExecutionFailure.class, () -> run(unchecked, "export default async () => 1", ExecutionLimits.defaults()));
        assertFalse(unchecked.sourceVerified(), "a module that fails the check is never reported as checked");
    }

    @Test void stillRejectsAsyncModules() {
        var engine = new GraalActionEngine(GraalActionEngine.prepare(ExecutionLimits.defaults()));
        var failure = assertThrows(ExecutionFailure.class, () -> run(engine, "export default async () => 1", ExecutionLimits.defaults()));
        assertEquals(ExecutionFailure.Code.INVALID_RESULT, failure.code());
    }

    @Test void idleTimeIsNotChargedAndQuotasStillApply() throws Exception {
        var limits = new ExecutionLimits(10000, 500, 32, 256, Long.MAX_VALUE, 262144, 65536, 65536, 8192, 64);
        var idle = new GraalActionEngine(GraalActionEngine.prepare(limits));
        Thread.sleep(700);
        assertEquals(1, run(idle, "export default () => 1", limits).result().asInt());
        var busy = new GraalActionEngine(GraalActionEngine.prepare(limits));
        Thread.sleep(700);
        var failure = assertThrows(ExecutionFailure.class, () -> run(busy, "export default () => {while(true) {}}", limits));
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, failure.code());
    }

    @Test void sandboxForOtherLimitsIsReplaced() {
        var engine = new GraalActionEngine(GraalActionEngine.prepare(ExecutionLimits.defaults()));
        var smallOutput = new ExecutionLimits(10000, 2000, 32, 256, 2_000_000, 262144, 65536, 65536, 100, 64);
        var failure = assertThrows(ExecutionFailure.class, () -> run(engine, "export default () => {print('x'.repeat(500)); return 1;}", smallOutput));
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, failure.code(), "the 8 KiB output budget of the prepared sandbox must not apply");
    }
}
