package io.dsh.runtime.persistence;

import static org.junit.jupiter.api.Assertions.*;

import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class CapacityGateTest {
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();

    @Test void oneTenantMayHoldEveryPermitWithoutContention() {
        var gate = new CapacityGate(new CapacityGate.Settings(3, 200, 10));
        var held = List.of(gate.enter(a), gate.enter(a), gate.enter(a));
        assertEquals(3, gate.snapshot().held());
        held.forEach(CapacityGate.Permit::close);
        assertEquals(0, gate.snapshot().held());
    }

    @Test void aFullGateQueuesUpToTheWaitThenRejectsWithQueueTimeout() {
        var gate = new CapacityGate(new CapacityGate.Settings(1, 150, 10));
        try (var held = gate.enter(a)) {
            long started = System.nanoTime();
            var error = assertThrows(PlatformException.class, () -> gate.enter(b));
            long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertEquals(ErrorCode.RESOURCE_LIMIT, error.code());
            assertEquals("queue_timeout", error.details().get("rule"));
            assertEquals("1", error.details().get("retryAfterSeconds"));
            assertTrue(waited >= 140 && waited < 1000, "waited " + waited + " ms");
        }
        assertEquals(1, gate.snapshot().queueTimeouts());
        assertEquals(1L, gate.snapshot().rejectedByTenant().get(b));
    }

    @Test void theWaitCountsFromArrival() {
        var gate = new CapacityGate(new CapacityGate.Settings(1, 100, 10));
        try (var held = gate.enter(a)) {
            long arrived = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(200);
            long started = System.nanoTime();
            assertThrows(PlatformException.class, () -> gate.enter(b, arrived));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 50, "no time left: rejected at once");
        }
    }

    @Test void aReleasedPermitGoesToAWaiterWhoseQueueTimeIsReported() throws Exception {
        var gate = new CapacityGate(new CapacityGate.Settings(1, 2000, 10));
        var held = gate.enter(a);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var waiting = executor.submit(() -> { try (var permit = gate.enter(b)) { return permit.queuedMillis(); } });
            awaitWaiting(gate, 1);
            Thread.sleep(100);
            held.close();
            assertTrue(waiting.get(2, TimeUnit.SECONDS) >= 90);
        }
        held.close();
        assertEquals(0, gate.snapshot().held(), "closing twice releases once");
    }

    @Test void queueFullRejectsAtOnce() throws Exception {
        var gate = new CapacityGate(new CapacityGate.Settings(1, 2000, 1));
        try (var held = gate.enter(a); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> { try (var permit = gate.enter(b)) { return true; } });
            awaitWaiting(gate, 1);
            var error = assertThrows(PlatformException.class, () -> gate.enter(c));
            assertEquals("queue_full", error.details().get("rule"));
            held.close();
            assertTrue(first.get(2, TimeUnit.SECONDS));
        }
    }

    @Test void theTenantHoldingFewerPermitsIsServedFirstThenArrivalOrder() throws Exception {
        var gate = new CapacityGate(new CapacityGate.Settings(3, 5000, 100));
        // Tenant a holds two permits, b one: the gate is full.
        var a1 = gate.enter(a); var a2 = gate.enter(a); var b1 = gate.enter(b);
        var order = new ConcurrentLinkedQueue<String>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<?>>();
            // a queues first, then b, then c (holding none).
            futures.add(executor.submit(() -> take(gate, a, "a", order))); awaitWaiting(gate, 1);
            futures.add(executor.submit(() -> take(gate, b, "b", order))); awaitWaiting(gate, 2);
            futures.add(executor.submit(() -> take(gate, c, "c", order))); awaitWaiting(gate, 3);
            a1.close(); awaitHeldBy(order, 1);   // c holds none: served first although it arrived last
            a2.close(); awaitHeldBy(order, 2);   // now a holds 0, b holds 1, a: a is served
            b1.close(); awaitHeldBy(order, 3);
            for (var f : futures) f.get(2, TimeUnit.SECONDS);
        }
        assertEquals(List.of("c", "a", "b"), List.copyOf(order));
    }

    @Test void aSlowTenantCannotAccumulateThePermitsUnderContention() throws Exception {
        var gate = new CapacityGate(new CapacityGate.Settings(4, 5000, 1000));
        UUID slow = UUID.randomUUID(), fast = UUID.randomUUID();
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean(), measuring = new java.util.concurrent.atomic.AtomicBoolean();
        var maxSlow = new java.util.concurrent.atomic.AtomicInteger();
        var holding = new java.util.concurrent.atomic.AtomicInteger();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 8; i++) executor.submit(() -> {
                while (!stop.get()) try (var p = gate.enter(slow)) {
                    int now = holding.incrementAndGet();
                    if (measuring.get()) maxSlow.accumulateAndGet(now, Math::max);
                    Thread.sleep(40);
                    holding.decrementAndGet();
                } catch (Exception ignored) { }
                return null;
            });
            for (int i = 0; i < 8; i++) executor.submit(() -> {
                while (!stop.get()) try (var p = gate.enter(fast)) { Thread.sleep(1); } catch (Exception ignored) { }
                return null;
            });
            // Before the fast tenant queues, and once it stops, the slow one may take every permit: that is allowed.
            // Measure the contended steady state only.
            Thread.sleep(300);
            measuring.set(true);
            Thread.sleep(800);
            measuring.set(false);
            stop.set(true);
        }
        assertTrue(maxSlow.get() <= 3, "the slow tenant held at most " + maxSlow.get() + " of 4 permits while the fast one waited");
        assertTrue(gate.snapshot().admitted() > 200, "the fast tenant kept being served");
    }

    // The tests below drive the gate with their own clock: time passes only where they say so.

    @Test @Timeout(10) void anIdlePeriodDoesNotTurnQueueingIntoRejection() throws Exception {
        var clock = new AtomicLong(1);
        var gate = new CapacityGate(new CapacityGate.Settings(1, 1000, 100), clock::get);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            // A busy period: every release goes to a waiting request, calls take 5 ms.
            for (int i = 0; i < 20; i++) handOff(gate, executor, clock, 5);
            clock.addAndGet(TimeUnit.HOURS.toNanos(1));
            // Busy again. The hour must not count as the time one hand-off takes: the calls are as fast as before.
            for (int i = 0; i < 3; i++) handOff(gate, executor, clock, 5);
        }
        assertEquals(0, gate.snapshot().earlyRejects());
        assertEquals(23, gate.snapshot().queued());
    }

    @Test @Timeout(10) void aRequestIsRejectedAtOnceWhenTheCallsAheadOfItTakeLongerThanItMayWait() throws Exception {
        var clock = new AtomicLong(1);
        var gate = new CapacityGate(new CapacityGate.Settings(2, 1000, 100), clock::get);
        // Calls hold a permit for 300 ms: with 2 permits one is released every 150 ms, so six requests are served within 1 s.
        for (int i = 0; i < 20; i++) hold(gate, clock, 300);
        var held = List.of(gate.enter(a), gate.enter(a));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var waiting = new ArrayList<Future<CapacityGate.Permit>>();
            for (int i = 1; i <= 6; i++) { waiting.add(executor.submit(() -> gate.enter(b))); awaitWaiting(gate, i); }
            var error = assertThrows(PlatformException.class, () -> gate.enter(b));
            assertEquals("queue_timeout", error.details().get("rule"));
            assertEquals(1, gate.snapshot().earlyRejects(), "the seventh was not queued");
            assertEquals(6, gate.snapshot().waiting());
            held.forEach(CapacityGate.Permit::close);
            for (var next : waiting) next.get(2, TimeUnit.SECONDS).close();
        }
        assertEquals(0, gate.snapshot().held());
    }

    @Test @Timeout(10) void aPredictionThatIsTooHighCorrectsItselfWhileNothingQueues() throws Exception {
        var clock = new AtomicLong(1);
        var gate = new CapacityGate(new CapacityGate.Settings(2, 1000, 100), clock::get);
        // Calls of 4 s: a permit is released every 2 s, longer than any request may wait.
        for (int i = 0; i < 20; i++) hold(gate, clock, 4000);
        var slow = List.of(gate.enter(a), gate.enter(a));
        assertThrows(PlatformException.class, () -> gate.enter(b));
        assertEquals(1, gate.snapshot().earlyRejects());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(4));
        slow.forEach(CapacityGate.Permit::close);
        // The calls become fast. Nothing was queued meanwhile: their releases alone bring the prediction down.
        for (int i = 0; i < 100; i++) hold(gate, clock, 4);
        assertEquals(0, gate.snapshot().queued());
        var fast = List.of(gate.enter(a), gate.enter(a));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var waiting = executor.submit(() -> gate.enter(b));
            awaitWaiting(gate, 1);
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(4));
            fast.forEach(CapacityGate.Permit::close);
            waiting.get(2, TimeUnit.SECONDS).close();
        }
        assertEquals(1, gate.snapshot().earlyRejects());
    }

    /** One call of {@code millis} without contention. */
    private void hold(CapacityGate gate, AtomicLong clock, long millis) {
        var permit = gate.enter(a);
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis));
        permit.close();
    }
    /** A call of {@code millis} holding the only permit while another waits for it, which then takes as long. */
    private void handOff(CapacityGate gate, ExecutorService executor, AtomicLong clock, long millis) throws Exception {
        var held = gate.enter(a);
        var waiting = executor.submit(() -> gate.enter(b));
        awaitWaiting(gate, 1);
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis));
        held.close();
        var next = waiting.get(2, TimeUnit.SECONDS);
        clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis));
        next.close();
    }
    private static Void take(CapacityGate gate, UUID tenant, String name, Queue<String> order) {
        var permit = gate.enter(tenant);
        order.add(name);
        // Kept: the test releases the initial permits only; leaving these held keeps the counts deterministic.
        return null;
    }
    private static void awaitWaiting(CapacityGate gate, int waiting) throws InterruptedException {
        for (int i = 0; i < 200 && gate.snapshot().waiting() < waiting; i++) Thread.sleep(5);
        assertEquals(waiting, gate.snapshot().waiting());
    }
    private static void awaitHeldBy(Queue<String> order, int size) throws InterruptedException {
        for (int i = 0; i < 200 && order.size() < size; i++) Thread.sleep(5);
        assertEquals(size, order.size());
    }
}
