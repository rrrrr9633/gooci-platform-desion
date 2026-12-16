package io.dsh.runtime.engine;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Contexts of one shared isolate, as a long-lived Worker uses them: every execution still starts from a fresh, hardened
 * context with its own limits, and the process does not grow with each execution the way an isolate per call does.
 */
class SharedIsolateTest {
    private static final ExecutionIdentity IDENTITY = new ExecutionIdentity("tenant-a", "app-a", "dev", "invocation-a");
    private static final String PROBE = """
            globalThis.counter = (globalThis.counter || 0) + 1;
            export default () => ({
              counter: globalThis.counter,
              hardened: ['Pro'+'mise', 'queueMicrotask', 'Atomics', 'SharedArrayBuffer', 'acorn'].every(k => globalThis[k] === undefined)
            })
            """;
    private static GraalActionEngine.SharedIsolate isolate;

    @BeforeAll static void open() { isolate = GraalActionEngine.isolate(ExecutionLimits.defaults()); }
    @AfterAll static void close() { isolate.close(); }

    /** {@code prepared}: the context is built ahead, as a Worker does after each reply; otherwise the execution builds it. */
    private static ExecutionResult run(String module, ExecutionLimits limits, boolean prepared) {
        var engine = new GraalActionEngine(prepared ? GraalActionEngine.prepare(limits, isolate) : null, false, isolate);
        return engine.execute(module, JsonCodec.parse("null"), IDENTITY, limits);
    }

    private static ExecutionFailure.Code failure(String module, ExecutionLimits limits, boolean prepared) {
        return assertThrows(ExecutionFailure.class, () -> run(module, limits, prepared)).code();
    }

    @Test void everyExecutionGetsAFreshHardenedContext() {
        for (boolean prepared : new boolean[]{true, false, true}) {
            var result = run(PROBE, ExecutionLimits.defaults(), prepared).result();
            assertEquals(1, result.get("counter").asInt(), "no global survives its context");
            assertTrue(result.get("hardened").asBoolean());
        }
    }

    @Test void limitsApplyPerContextAndTheIsolateOutlivesThem() {
        var cpu = new ExecutionLimits(10000, 300, 32, 256, Long.MAX_VALUE, 262144, 65536, 65536, 8192, 64);
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, failure("export default () => {while(true) {}}", cpu, true));
        var heap = new ExecutionLimits(15000, 10000, 8, 256, 100_000_000, 262144, 65536, 65536, 8192, 64);
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT,
                failure("export default () => {const a=[]; for(let i=0;i<100;i++) a.push(new Array(100000).fill(i)); return 1;}", heap, false));
        var wall = new ExecutionLimits(1000, 10000, 32, 256, Long.MAX_VALUE, 262144, 65536, 65536, 8192, 64);
        assertEquals(ExecutionFailure.Code.DEADLINE_EXCEEDED, failure("export default () => {while(true) {}}", wall, true));
        assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, failure("export default () => {print('x'.repeat(9000)); return 1;}", ExecutionLimits.defaults(), true));
        assertEquals(1, run(PROBE, ExecutionLimits.defaults(), true).result().get("counter").asInt(), "the isolate still serves executions");
    }

    @Test void aBudgetTheSharedIsolateCannotGiveGetsItsOwnIsolate() {
        var smaller = new ExecutionLimits(10000, 2000, 32, 128, 2_000_000, 262144, 65536, 65536, 8192, 64);
        assertEquals(1, run(PROBE, smaller, true).result().get("counter").asInt(), "fits into the shared isolate");
        var larger = new ExecutionLimits(10000, 2000, 32, 384, 2_000_000, 262144, 65536, 65536, 8192, 64);
        assertEquals(1, run(PROBE, larger, true).result().get("counter").asInt(), "runs in an isolate of its own");
    }

    @Test void theBudgetGrowsWithTheSlotsAndContextsRunInParallel() throws Exception {
        assertEquals(256, isolate.megabytes(), "one slot keeps the per-call budget");
        try (var shared = GraalActionEngine.isolate(ExecutionLimits.defaults(), 8)) {
            assertEquals(128 + 8 * (32 + 16), shared.megabytes());
            var limits = new ExecutionLimits(20_000, 15_000, 32, 256, 4_000_000_000L, 262144, 65536, 65536, 8192, 64);
            String busy = "export default () => { let x = 0; for (let i = 0; i < 4000000; i++) { x = (x + i) % 1000003; } return x; }";
            java.util.function.Supplier<Long> once = () -> {
                long started = System.nanoTime();
                new GraalActionEngine(null, true, shared).execute(busy, JsonCodec.parse("null"), IDENTITY, limits);
                return (System.nanoTime() - started) / 1_000_000;
            };
            for (int i = 0; i < 3; i++) once.get();
            long single = once.get();
            long started = System.nanoTime();
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
                var runs = new java.util.ArrayList<java.util.concurrent.Future<Long>>();
                for (int i = 0; i < 4; i++) runs.add(pool.submit(once::get));
                for (var run : runs) run.get();
            }
            long four = (System.nanoTime() - started) / 1_000_000;
            // Serialized, four executions would take about four times as long as one.
            assertTrue(four < single * 3 + 200, "4 concurrent executions took " + four + " ms, one took " + single + " ms");
        }
    }

    @Test void processDoesNotGrowWithEachExecution() throws Exception {
        long baseline = nativeBytes();
        Assumptions.assumeTrue(baseline > 0, "resident memory is not readable on this platform");
        // A module of about 11 KB, checked by acorn on every execution: the case that grew most with an isolate per call.
        var module = new StringBuilder();
        for (int i = 0; i < 120; i++)
            module.append("function f").append(i).append("(x) { const y = [x, ").append(i).append("].map(v => v * 2); return y.reduce((a, b) => a + b, 0) }\n");
        module.append("export default () => f1(2) + f119(3)\n");
        for (int i = 0; i < 10; i++) run(module.toString(), ExecutionLimits.defaults(), true);
        long before = nativeBytes();
        for (int i = 0; i < 40; i++) assertEquals(250, run(module.toString(), ExecutionLimits.defaults(), true).result().asInt());
        long grown = nativeBytes() - before;
        // An isolate per execution grew by tens of megabytes per execution here; the shared isolate stays in the noise.
        assertTrue(grown < 250L * 1024 * 1024, "native memory grew by " + grown / (1024 * 1024) + " MB over 40 executions");
    }

    /** Resident memory outside the committed Java heap, or 0 when the platform does not report it. */
    private static long nativeBytes() throws IOException, InterruptedException {
        System.gc();
        long heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getCommitted();
        long resident = 0;
        var status = Path.of("/proc/self/status");
        if (Files.isReadable(status)) {
            for (String line : Files.readAllLines(status))
                if (line.startsWith("VmRSS:")) resident = Long.parseLong(line.replaceAll("[^0-9]", "")) * 1024;
        } else {
            var ps = new ProcessBuilder("ps", "-o", "rss=", "-p", Long.toString(ProcessHandle.current().pid())).start();
            String out = new String(ps.getInputStream().readAllBytes()).trim();
            if (ps.waitFor() == 0 && out.matches("\\d+")) resident = Long.parseLong(out) * 1024;
        }
        return resident == 0 ? 0 : resident - heap;
    }
}
