package io.dsh.runtime.dispatcher;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.dsh.runtime.contract.ExecutionEnvelope;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The pool keeps its Worker processes running for any invocation, routes interleaved lines by their key, prefers ready
 * and less busy processes, and replaces processes that are due, retiring, stuck, broken or gone. The Workers here are
 * shell stand-ins: requests are {@code {"id":"<key>"}}, and the key of an output line is the first {@code "id"} in it.
 */
class WorkerPoolTest {
    private static final Pattern ID = Pattern.compile("\"id\":\"([^\"]+)\"");
    private static final Function<String, String> KEY = line -> { var m = ID.matcher(line); return m.find() ? m.group(1) : null; };
    /** Reads the handshake, then answers every request line with a JSON line carrying its process ID. */
    private static final String ECHO = "IFS= read -r handshake; while IFS= read -r line; do printf '{\"pid\":%s,\"got\":%s}\\n' \"$$\" \"$line\"; done";
    private static final String READY = "printf '{\"ready\":true}\\n'; ";
    private static final ObjectMapper JSON = new ObjectMapper();

    /** A stand-in Worker: {@code sh -c <script> sh --dispatch --slots <n>}. */
    private static List<String> worker(String script) { return List.of("/bin/sh", "-c", script, "sh"); }
    private static WorkerPool pool(String script, int workers, int slots) { return pool(script, workers, slots, 1_000_000); }
    private static WorkerPool pool(String script, int workers, int slots, long maxCalls) {
        return new WorkerPool(worker(script), new WorkerPool.Settings(workers, slots, maxCalls, 3_600_000, 0), KEY);
    }
    private static WorkerPool.Result call(WorkerPool pool, String key) {
        return pool.launch(key, signer -> "{\"id\":\"" + key + "\"}", 5_000, reply -> false, null);
    }

    @Test void keepsItsWorkersRunningAndRoutesRepliesByKey() throws Exception {
        try (var pool = pool(ECHO, 2, 1)) {
            await(() -> pool.pids().size() == 2, "the Workers start ahead of any request");
            var first = call(pool, "a1");
            var second = call(pool, "a2");
            assertTrue(first.stdout().contains("\"id\":\"a1\""), first.stdout());
            assertTrue(second.stdout().contains("\"id\":\"a2\""), second.stdout());
            assertEquals("warming", first.start(), "these stand-ins never say they are ready");
            assertTrue(pool.pids().containsAll(List.of(pid(first), pid(second))));
            assertEquals(2, pool.pids().size(), "Workers are kept, not replaced per invocation");
        }
    }

    @Test void oneWorkerRunsUpToItsSlotsAtOnce() throws Exception {
        // Replies only once it has both requests, and in reverse order: each reply still reaches its own caller.
        String reverse = "IFS= read -r h; IFS= read -r a; IFS= read -r b; printf '{\"got\":%s}\\n' \"$b\"; printf '{\"got\":%s}\\n' \"$a\"; cat > /dev/null";
        try (var pool = pool(reverse, 1, 2); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var x = threads.submit(() -> call(pool, "x"));
            var y = threads.submit(() -> call(pool, "y"));
            assertTrue(x.get(10, TimeUnit.SECONDS).stdout().contains("\"id\":\"x\""));
            assertTrue(y.get(10, TimeUnit.SECONDS).stdout().contains("\"id\":\"y\""));
            assertEquals(1, pool.pids().size());
        }
    }

    @Test void theLeastBusyWorkerTakesTheNextInvocation() throws Exception {
        // One request at a time: a capability call, its answer, then the reply.
        String hold = "IFS= read -r h; while IFS= read -r line; do printf '{\"call\":%s}\\n' \"$line\"; IFS= read -r answer;"
                + " printf '{\"pid\":%s,\"got\":%s}\\n' \"$$\" \"$line\"; done";
        try (var pool = pool(hold, 2, 2); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            await(() -> pool.pids().size() == 2, "two Workers start");
            var held = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var first = threads.submit(() -> pool.launch("p", signer -> "{\"id\":\"p\"}", 10_000, reply -> false, line -> {
                held.countDown();
                try { release.await(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
                return "{\"seq\":1}";
            }));
            assertTrue(held.await(5, TimeUnit.SECONDS));
            var second = pool.launch("q", signer -> "{\"id\":\"q\"}", 10_000, reply -> false, line -> "{\"seq\":1}");
            release.countDown();
            assertNotEquals(pid(first.get(10, TimeUnit.SECONDS)), pid(second), "the idle Worker took the second invocation");
        }
    }

    @Test void capabilityCallsAreAnsweredOnTheInvokingThreadAndSignedForTheChosenWorker() throws Exception {
        String script = "IFS= read -r handshake; IFS= read -r request; printf '{\"call\":%s}\\n' \"$request\"; IFS= read -r answer;"
                + " printf '{\"handshake\":%s,\"request\":%s,\"answer\":%s}\\n' \"$handshake\" \"$request\" \"$answer\"; cat > /dev/null";
        var invoking = Thread.currentThread();
        try (var pool = pool(script, 1, 1)) {
            var result = pool.launch("k", signer -> "{\"id\":\"k\",\"signature\":\"" + signer.sign("envelope") + "\"}", 5_000, reply -> false, call -> {
                assertSame(invoking, Thread.currentThread());
                assertTrue(call.startsWith("{\"call\":{\"id\":\"k\""), call);
                return "{\"seq\":1}";
            });
            assertFalse(result.timedOut());
            var reply = JSON.readValue(result.stdout(), Map.class);
            assertEquals(Map.of("seq", 1), reply.get("answer"));
            byte[] key = Base64.getDecoder().decode((String) ((Map<?, ?>) reply.get("handshake")).get("envelopeKey"));
            String signature = (String) ((Map<?, ?>) reply.get("request")).get("signature");
            assertTrue(ExecutionEnvelope.verify(key, "envelope", signature), "signed with the key of the Worker that ran it");
        }
    }

    @Test void aRejectedCapabilityCallKillsTheWorkerAndFailsItsOtherInvocationsAtOnce() throws Exception {
        String script = "IFS= read -r h; IFS= read -r a; IFS= read -r b; printf '{\"call\":%s}\\n' \"$a\"; sleep 30";
        try (var pool = pool(script, 1, 2); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            await(() -> pool.pids().size() == 1, "the Worker starts");
            long old = pool.pids().getFirst(), started = System.nanoTime();
            var x = threads.submit(() -> pool.launch("x", signer -> "{\"id\":\"x\"}", 20_000, reply -> false, call -> null));
            var y = threads.submit(() -> pool.launch("y", signer -> "{\"id\":\"y\"}", 20_000, reply -> false, call -> null));
            for (var result : List.of(x.get(10, TimeUnit.SECONDS), y.get(10, TimeUnit.SECONDS))) {
                assertEquals("", result.stdout());
                assertFalse(result.timedOut());
            }
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, "both failed at once, not at their deadline");
            await(() -> pool.pids().size() == 1 && !pool.pids().contains(old), "a replacement starts");
        }
    }

    @Test void aWorkerPastTheDeadlineIsKilledAndReplaced() throws Exception {
        try (var pool = pool("sleep 30", 1, 1)) {
            await(() -> pool.pids().size() == 1, "the Worker starts");
            long old = pool.pids().getFirst(), started = System.nanoTime();
            var result = pool.launch("a", signer -> "1".repeat(1024 * 1024), 500, reply -> false, null);
            assertTrue(result.timedOut());
            assertTrue((System.nanoTime() - started) / 1_000_000 < 4_000, "a full stdin pipe must not block past the deadline");
            await(() -> pool.pids().size() == 1 && !pool.pids().contains(old), "a replacement starts");
        }
    }

    @Test void aRetiringReplyDrainsTheWorker() throws Exception {
        try (var pool = pool(READY + ECHO, 1, 1)) {
            await(() -> pool.ready() == 1, "the Worker says it is ready");
            var first = pool.launch("a", signer -> "{\"id\":\"a\"}", 5_000, reply -> true, null);
            assertEquals("ready", first.start());
            await(() -> pool.ready() == 1 && !pool.pids().contains(pid(first)), "the drained Worker is closed and replaced");
            assertNotEquals(pid(first), pid(call(pool, "b")));
        }
    }

    @Test void aDueWorkerServesUntilItsReplacementIsReadyThenDrains() throws Exception {
        try (var pool = pool(READY + ECHO, 1, 1, 2)) {
            await(() -> pool.ready() == 1, "the Worker says it is ready");
            long first = pid(call(pool, "a"));
            assertEquals(first, pid(call(pool, "b")), "due after its second invocation, not before");
            await(() -> pool.ready() == 1 && !pool.pids().contains(first), "replaced once the new Worker is ready");
            assertNotEquals(first, pid(call(pool, "c")));
        }
    }

    @Test void aWorkerThatExitsFailsItsInvocationAtOnceAndIsReplaced() throws Exception {
        try (var pool = pool("IFS= read -r h; IFS= read -r line; exit 3", 1, 1)) {
            long started = System.nanoTime();
            var result = call(pool, "a");
            assertEquals("", result.stdout());
            assertEquals(3, result.exitCode());
            assertFalse(result.timedOut());
            assertTrue((System.nanoTime() - started) / 1_000_000 < 4_000);
            await(() -> pool.pids().size() == 1, "a replacement starts");
        }
    }

    @Test void outputForNoRunningInvocationKillsTheWorker() {
        try (var pool = pool("IFS= read -r h; IFS= read -r line; printf '{\"nobody\":1}\\n'; sleep 30", 1, 1)) {
            long started = System.nanoTime();
            var result = call(pool, "a");
            assertEquals("", result.stdout());
            assertTrue((System.nanoTime() - started) / 1_000_000 < 4_000, "killed at once");
        }
    }

    @Test void closeStopsEveryWorker() throws Exception {
        var pool = pool(ECHO, 2, 1);
        await(() -> pool.pids().size() == 2, "two Workers start");
        var processes = pool.pids().stream().map(pid -> ProcessHandle.of(pid).orElseThrow()).toList();
        pool.close();
        for (var process : processes) process.onExit().get(5, TimeUnit.SECONDS);
        assertEquals("unavailable", call(pool, "a").start(), "nothing runs after close");
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail(what);
            Thread.sleep(10);
        }
    }

    private static long pid(WorkerPool.Result result) {
        var matcher = Pattern.compile("\"pid\":(\\d+)").matcher(result.stdout());
        assertTrue(matcher.find(), result.stdout());
        return Long.parseLong(matcher.group(1));
    }
}
