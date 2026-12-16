package io.dsh.runtime.worker;

import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.contract.ExecutionEnvelope;
import io.dsh.runtime.contract.WorkerDispatch;
import io.dsh.runtime.engine.ExecutionFailure;
import io.dsh.runtime.engine.ExecutionIdentity;
import io.dsh.runtime.engine.ExecutionLimits;
import io.dsh.runtime.contract.SourceValidation;
import io.dsh.runtime.engine.ExecutionResult;
import io.dsh.runtime.engine.GraalActionEngine;
import io.dsh.runtime.engine.HostCapability;
import io.dsh.runtime.engine.JsonCodec;
import io.dsh.runtime.sdk.FunctionRunner;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dispatch mode: signed envelopes from the trusted dispatcher on stdin, one per line, each answered by one JSON reply line
 * on stdout. The first stdin line is the handshake with this process's envelope key (only the dispatcher that started it
 * has it); nothing else on stdin is trusted before the HMAC signature, expiry and content hashes have been checked.
 * {@link #warmUp} does everything that does not depend on a dispatch before the process reads stdin; then the process
 * says it is ready.
 * <p>
 * The process serves any tenant, application and environment, up to {@code --slots} invocations at a time on slot
 * threads (decision D2 in docs/m5-capacity.md): every invocation gets a fresh context in the process's one shared isolate
 * (see {@link GraalActionEngine.SharedIsolate}) with its own deadline and limits. Lines of concurrent invocations
 * interleave and carry their execution ID.
 * <p>
 * The Worker holds no database credential or connection and needs no network: each host capability call of the guest
 * (data operations, {@code ctx.tx}, {@code ctx.fail}, diagnostic locations) is written to stdout as a {@code call} line and
 * answered by the dispatcher on stdin, which runs it in the trusted process (see {@link WorkerDispatch}). The reply line
 * reports only the guest's own outcome: {@code guest} {@code RETURNED} with its result, or {@code FAILED} with the engine
 * diagnostic; the dispatcher decides commit and the final status.
 * <p>
 * Application failures and exceeded limits end only their own invocation. A rejected dispatch, a broken capability channel
 * or a platform failure makes the process refuse later dispatches and ask to be drained ({@code retiring}); the
 * dispatcher closes stdin once nothing runs there any more, and the process exits after the invocations still running.
 * Without a shared isolate every reply asks to be drained, since an isolate per call does not give its memory back.
 */
final class DispatchMain {
    static final int MAX_REQUEST_BYTES = 2 * 1024 * 1024;
    static final int MAX_SLOTS = 64;
    private static final long CLOCK_SKEW_MS = 5_000;
    /**
     * A guest waiting for a capability answer gives up this long after its deadline; by then the engine has cancelled it
     * and reports the deadline rather than a channel failure.
     */
    private static final long ANSWER_GRACE_NANOS = TimeUnit.MILLISECONDS.toNanos(500);
    private static final String ANSWER = "{\"answer\":";
    private static final Object END = new Object();
    private DispatchMain() {}

    /**
     * Process state that only depends on the launch: the execution slots, the shared isolate (null when it could not be
     * created), clean contexts prepared ahead, and when warm-up finished.
     */
    record Warm(int slots, GraalActionEngine.SharedIsolate isolate, Contexts contexts, long readyMs) {}

    /** {@code --slots <n>}: invocations that run at once (1 without arguments). */
    static int slots(String[] args) {
        if (args.length == 0) return 1;
        if (args.length != 2 || !"--slots".equals(args[0]) || !args[1].matches("[0-9]{1,2}")
                || Integer.parseInt(args[1]) < 1 || Integer.parseInt(args[1]) > MAX_SLOTS)
            throw new IllegalArgumentException("Expected --slots <1.." + MAX_SLOTS + ">");
        return Integer.parseInt(args[1]);
    }

    /**
     * Loads the protocol classes, the shared isolate sized for the slots and clean contexts for the default limits.
     * Failures are not fatal: a dispatch then loads what it needs itself and reports any problem as usual.
     */
    static Warm warmUp(String[] args) {
        int slots = 1;
        try {
            slots = slots(args);
            ExecutionEnvelope.verify(new byte[ExecutionEnvelope.KEY_BYTES], "warm-up", "");
            JsonCodec.MAPPER.readerFor(WorkerDispatch.Handshake.class);
            JsonCodec.MAPPER.readerFor(WorkerDispatch.Request.class);
            JsonCodec.MAPPER.readerFor(ExecutionEnvelope.class);
            JsonCodec.MAPPER.readerFor(WorkerDispatch.AnswerLine.class);
        } catch (Exception | LinkageError e) {
            System.err.println("warm_up_partial: " + e.getClass().getSimpleName());
        }
        GraalActionEngine.SharedIsolate isolate = null;
        try { isolate = GraalActionEngine.isolate(ExecutionLimits.defaults(), slots); }
        catch (Exception | LinkageError e) { System.err.println("shared_isolate_unavailable: " + e.getClass().getSimpleName()); }
        // Without a shared isolate every context has an isolate of its own: prepare just one.
        var contexts = new Contexts(isolate, isolate == null ? 1 : Math.min(slots, 4));
        return new Warm(slots, isolate, contexts, ManagementFactory.getRuntimeMXBean().getUptime());
    }

    static int run(String[] args, InputStream stdin, PrintStream output) { return run(args, stdin, output, null); }

    /**
     * Serves dispatches until stdin ends, then waits for the invocations still running. Returns the worst dispatch status:
     * 0 all succeeded, 1 a guest failed, 2 a dispatch was rejected or the handshake failed.
     */
    static int run(String[] args, InputStream stdin, PrintStream output, Warm warm) {
        var in = new BufferedInputStream(stdin);
        var out = new Output(output);
        try {
            int slots;
            byte[] key;
            try {
                slots = slots(args);
                // The dispatcher prefers Workers that have warmed up.
                if (warm != null) out.line("{\"ready\":true}");
                String first = readLine(in);
                if (first == null) return 2;
                var handshake = JsonCodec.MAPPER.readValue(first, WorkerDispatch.Handshake.class);
                key = handshake == null || handshake.envelopeKey() == null ? null : Base64.getDecoder().decode(handshake.envelopeKey());
                if (key == null || key.length != ExecutionEnvelope.KEY_BYTES) throw new SecurityException("Invalid handshake");
            } catch (Exception e) { reject(out, null, e); return 2; }
            var server = new Server(key, slots, warm, out);
            try {
                while (true) {
                    String line;
                    try { line = readLine(in); }
                    catch (Exception e) { reject(out, null, e); server.refuse(); break; }
                    if (line == null) break;
                    server.accept(line);
                }
            } finally { server.finish(); }
            return server.status();
        } finally {
            if (warm != null) {
                warm.contexts().close();
                if (warm.isolate() != null) warm.isolate().close();
            }
        }
    }

    /** The dispatches of one process: requests run on slot threads; answers go to the invocation waiting for them. */
    private static final class Server {
        private final byte[] key;
        private final Warm warm;
        private final Output out;
        private final ExecutorService slots;
        private final Map<String, Proxy> waiting = new ConcurrentHashMap<>();
        private final AtomicInteger worst = new AtomicInteger();
        private final AtomicLong dispatches = new AtomicLong();
        /** After a rejected dispatch every later one is refused; the dispatcher drains this process. */
        private volatile boolean refusing;
        /** Standard input ended: no answer can arrive any more. */
        private volatile boolean ended;

        Server(byte[] key, int slots, Warm warm, Output out) {
            this.key = key; this.warm = warm; this.out = out;
            this.slots = Executors.newFixedThreadPool(slots, Thread.ofPlatform().daemon().name("dsh-slot-", 1).factory());
        }

        void accept(String line) {
            if (line.startsWith(ANSWER)) { answer(line); return; }
            long number = dispatches.incrementAndGet(), arrived = System.nanoTime();
            // The dispatcher never sends more requests than there are slots; any beyond them wait for a free slot.
            slots.execute(() -> worst.accumulateAndGet(handle(line, arrived, number), Math::max));
        }

        void refuse() { refusing = true; }

        /** Standard input ended: invocations waiting for an answer fail, the others finish. */
        void finish() {
            ended = true;
            waiting.values().forEach(proxy -> proxy.deliver(END));
            slots.shutdown();
            try { if (!slots.awaitTermination(60, TimeUnit.SECONDS)) slots.shutdownNow(); }
            catch (InterruptedException e) { slots.shutdownNow(); Thread.currentThread().interrupt(); }
        }

        int status() { return worst.get(); }

        private void answer(String line) {
            WorkerDispatch.Answer answer;
            try { answer = JsonCodec.MAPPER.readValue(line, WorkerDispatch.AnswerLine.class).answer(); }
            catch (Exception e) { System.err.println("answer_rejected: " + e.getClass().getSimpleName()); refuse(); return; }
            var proxy = answer == null || answer.executionId() == null ? null : waiting.get(answer.executionId());
            // The invocation gave up past its deadline: the late answer has nobody to go to.
            if (proxy == null) { System.err.println("answer_unclaimed"); return; }
            proxy.deliver(answer);
        }

        /** One dispatch on a slot thread: verify, execute in a fresh context, reply. Returns its status (0, 1 or 2). */
        private int handle(String raw, long arrived, long number) {
            long started = System.nanoTime();
            String executionId = null;
            Proxy proxy = null;
            try {
                var request = JsonCodec.MAPPER.readValue(raw, WorkerDispatch.Request.class);
                if (request == null || request.envelope() == null || request.signature() == null || request.source() == null || request.input() == null)
                    throw new IllegalArgumentException("Incomplete dispatch");
                // Unverified, and only used to address the rejection to the invocation the dispatcher waits on.
                executionId = claimedExecution(request.envelope());
                if (refusing) throw new SecurityException("Dispatches are refused after a rejected one");
                if (!ExecutionEnvelope.verify(key, request.envelope(), request.signature()))
                    throw new SecurityException("Envelope signature rejected");
                if (SourceValidation.OPERATION.equals(JsonCodec.MAPPER.readTree(request.envelope()).path("operation").asText()))
                    return validateSource(request, arrived, number);
                var envelope = JsonCodec.MAPPER.readValue(request.envelope(), ExecutionEnvelope.class);
                executionId = envelope.executionId().toString();
                long now = System.currentTimeMillis();
                if (now > envelope.expiresAtEpochMs() || envelope.issuedAtEpochMs() > now + CLOCK_SKEW_MS)
                    throw new SecurityException("Envelope expired");
                if (!sha256(request.source()).equals(envelope.sourceSha256()) || !sha256(request.input()).equals(envelope.inputSha256()))
                    throw new SecurityException("Envelope content mismatch");
                // Dev seed rows are inserted by the dispatcher; a Worker never handles data.
                if (request.seed() != null || envelope.seedSha256() != null) throw new IllegalArgumentException("Seed is not a Worker input");
                if (envelope.deadlineMs() < 1 || envelope.deadlineMs() > 30_000) throw new IllegalArgumentException("Invalid deadline");
                if (!"dev".equals(envelope.channel()) && !"publish".equals(envelope.channel())) throw new IllegalArgumentException("Invalid channel");
                var identity = new ExecutionIdentity(envelope.tenantId().toString(), envelope.appId().toString(), envelope.environment(), executionId);
                var limits = ExecutionLimits.defaults().withWallTimeMillis(envelope.deadlineMs());
                var zone = java.time.ZoneId.of(envelope.timezone() == null ? "UTC" : envelope.timezone());
                proxy = new Proxy(executionId, started + TimeUnit.MILLISECONDS.toNanos(envelope.deadlineMs()) + ANSWER_GRACE_NANOS);
                if (waiting.putIfAbsent(executionId, proxy) != null) throw new SecurityException("Execution is already running");
                var isolate = warm == null ? null : warm.isolate();
                var engine = new GraalActionEngine(warm == null ? null : warm.contexts().take(), envelope.sourceChecked(), isolate);
                var logs = new ArrayList<JsonNode>();
                var body = new LinkedHashMap<String, Object>();
                body.put("executionId", executionId);
                String category = null;
                long executing = System.nanoTime();
                try {
                    ExecutionResult result = engine.execute(request.source(), envelope.sourceName(), JsonCodec.parse(request.input()), identity, zone,
                            limits, log -> logs.add(log.deepCopy()), proxy);
                    body.put("guest", "RETURNED");
                    body.put("result", result.result());
                } catch (ExecutionFailure failure) {
                    var diagnostic = FunctionRunner.engine(failure);
                    var location = FunctionRunner.location(failure);
                    body.put("guest", "FAILED");
                    body.put("error", location == null || diagnostic.location() != null ? diagnostic : diagnostic.withLocation(location));
                    category = diagnostic.category();
                }
                if (proxy.broken) throw new IllegalStateException("Capability channel failed");
                body.put("logs", logs);
                // For the dispatcher only: this source passed the synchronous-code check here.
                if (engine.sourceVerified()) body.put("sourceChecked", true);
                var timing = new LinkedHashMap<String, Object>();
                timing.put("executeMs", (System.nanoTime() - executing) / 1_000_000);
                timing.put("handleMs", (System.nanoTime() - arrived) / 1_000_000);
                timing.put("calls", proxy.seq);
                // warmUpMs: process start until it could take its first dispatch (usually ahead of any request).
                if (number == 1 && warm != null) timing.put("warmUpMs", warm.readyMs());
                timing.put("workerCall", number);
                body.put("timing", timing);
                // For the dispatcher only: drain this process.
                if (isolate == null || "PLATFORM".equals(category) || refusing) body.put("retiring", true);
                out.line(JsonCodec.stringify(body));
                return "RETURNED".equals(body.get("guest")) ? 0 : 1;
            } catch (Exception e) {
                refusing = true;
                reject(out, executionId, e);
                return 2;
            } finally {
                if (proxy != null) waiting.remove(proxy.executionId, proxy);
            }
        }

        /** A signed inspection cannot execute a module or issue a host capability call. */
        private int validateSource(WorkerDispatch.Request request, long arrived, long number) throws Exception {
            var envelope = JsonCodec.MAPPER.readValue(request.envelope(), SourceValidation.Envelope.class);
            long now = System.currentTimeMillis();
            if (envelope.executionId() == null || now > envelope.expiresAtEpochMs()
                    || envelope.issuedAtEpochMs() > now + CLOCK_SKEW_MS
                    || envelope.expiresAtEpochMs() - envelope.issuedAtEpochMs() > 30_000)
                throw new SecurityException("Source validation envelope expired");
            if (!SourceValidation.VERSION.equals(envelope.policyVersion())) throw new SecurityException("Source validation rules differ");
            if (!sha256(request.source()).equals(envelope.sourceSha256()) || !"{}".equals(request.input()) || request.seed() != null)
                throw new SecurityException("Source validation content mismatch");
            var body = new LinkedHashMap<String, Object>();
            body.put("executionId", envelope.executionId().toString());
            body.put("sourceSha256", envelope.sourceSha256());
            body.put("policyVersion", SourceValidation.VERSION);
            var engine = new GraalActionEngine(null, false, warm == null ? null : warm.isolate());
            boolean valid = false;
            try {
                engine.validateSource(request.source(), envelope.sourceName());
                valid = true;
            } catch (ExecutionFailure failure) {
                var error = new LinkedHashMap<String, Object>();
                error.put("code", failure.code().name());
                String message = switch (failure.code()) {
                    case RESOURCE_LIMIT -> "源码校验超出独立资源预算";
                    case DEADLINE_EXCEEDED -> "源码校验超时";
                    default -> failure.detail() == null ? "源码未通过同步语法校验" : failure.detail();
                };
                error.put("message", message);
                if (failure.location() != null) {
                    error.put("line", failure.location().line());
                    error.put("column", failure.location().column());
                }
                body.put("error", error);
                if (failure.code() == ExecutionFailure.Code.SANDBOX_UNAVAILABLE) body.put("retiring", true);
            }
            body.put("valid", valid);
            body.put("timing", Map.of("validateMs", (System.nanoTime() - arrived) / 1_000_000, "workerCall", number));
            if (warm == null || warm.isolate() == null) body.put("retiring", true);
            out.line(JsonCodec.stringify(body));
            return valid ? 0 : 1;
        }

        /**
         * The guest's host capability: each call is a {@code call} line on stdout, answered by the dispatcher with an
         * {@code answer} line for the same execution and sequence number. A broken channel fails the call and the dispatch.
         */
        private final class Proxy implements HostCapability {
            final String executionId;
            private final long deadline;
            private final BlockingQueue<Object> answers = new LinkedBlockingQueue<>();
            long seq;
            volatile boolean broken;

            Proxy(String executionId, long deadline) { this.executionId = executionId; this.deadline = deadline; }

            void deliver(Object answer) { answers.add(answer); }

            @Override public String call(String operation, String payload) {
                if (broken) throw new IllegalStateException("Capability channel failed");
                long next = seq + 1;
                Object received;
                try {
                    if (ended) throw new IllegalStateException("Dispatcher closed the channel");
                    out.line(JsonCodec.stringify(new WorkerDispatch.CallLine(new WorkerDispatch.Call(executionId, next, operation, payload))));
                    long left = deadline - System.nanoTime();
                    received = left <= 0 ? null : answers.poll(left, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw broken(e);
                } catch (Exception e) { throw broken(e); }
                // Past the deadline the engine has cancelled the guest and reports the deadline; a late answer is dropped.
                if (received == null) throw new IllegalStateException("Capability answer past the deadline");
                if (!(received instanceof WorkerDispatch.Answer answer) || answer.seq() != next || answer.value() == null)
                    throw broken(new IllegalStateException(received == END ? "Dispatcher closed the channel" : "Unexpected answer"));
                seq = next;
                return answer.value();
            }

            private IllegalStateException broken(Exception e) {
                broken = true;
                System.err.println("capability_channel_failed: " + e.getClass().getSimpleName());
                return new IllegalStateException("Capability channel failed");
            }
        }
    }

    /**
     * Clean contexts built ahead in the process's isolate, off the requests' path: at most {@code target}, refilled in the
     * background whenever an invocation takes one. An invocation that finds none builds its own.
     */
    static final class Contexts implements AutoCloseable {
        private final GraalActionEngine.SharedIsolate isolate;
        private final int target;
        private final ArrayDeque<GraalActionEngine.Prepared> ready = new ArrayDeque<>();
        private final ExecutorService builder = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("dsh-context-builder").factory());
        private int building;
        private boolean closed;

        Contexts(GraalActionEngine.SharedIsolate isolate, int target) {
            this.isolate = isolate; this.target = target;
            // The first dispatch does not wait for a context; the rest are built in the background.
            var first = prepare(isolate);
            synchronized (this) {
                if (first != null) ready.addLast(first);
                refill();
            }
        }

        synchronized GraalActionEngine.Prepared take() {
            var context = ready.pollFirst();
            refill();
            return context;
        }

        /** Caller holds the lock. */
        private void refill() {
            while (!closed && ready.size() + building < target) {
                building++;
                builder.execute(() -> {
                    var context = prepare(isolate);
                    synchronized (this) {
                        building--;
                        if (!closed && context != null) { ready.addLast(context); return; }
                    }
                    if (context != null) context.close();
                });
            }
        }

        @Override public void close() {
            List<GraalActionEngine.Prepared> left;
            synchronized (this) {
                closed = true;
                left = new ArrayList<>(ready);
                ready.clear();
            }
            builder.shutdownNow();
            left.forEach(GraalActionEngine.Prepared::close);
        }
    }

    /** Lines of concurrent invocations never interleave within a line. */
    private static final class Output {
        private final PrintStream stream;
        Output(PrintStream stream) { this.stream = stream; }
        synchronized void line(String text) { stream.println(text); stream.flush(); }
    }

    /** Reason for the dispatcher's server log on stderr; never the request content. */
    private static void reject(Output out, String executionId, Exception e) {
        String reason = e instanceof SecurityException || e instanceof IllegalArgumentException ? e.getMessage()
                : e instanceof com.fasterxml.jackson.core.JsonProcessingException j ? j.getOriginalMessage() : null;
        System.err.println("dispatch_rejected: " + e.getClass().getSimpleName() + (reason == null ? "" : ": "
                + (reason.length() > 300 ? reason.substring(0, 300) : reason)));
        // Never echo the rejected request; the dispatcher maps this to a platform failure and drains the process.
        var body = new LinkedHashMap<String, Object>();
        if (executionId != null) body.put("executionId", executionId);
        body.put("status", "FAILED");
        body.put("error", Map.of("category", "PLATFORM", "code", "INVALID_DISPATCH", "message", "Worker rejected the dispatch"));
        body.put("retiring", true);
        out.line(JsonCodec.stringify(body));
    }

    /** The execution ID an envelope claims, read before it is verified; null when there is none. */
    private static String claimedExecution(String envelope) {
        try {
            var id = JsonCodec.MAPPER.readTree(envelope).get("executionId");
            return id != null && id.isTextual() ? UUID.fromString(id.asText()).toString() : null;
        } catch (Exception e) { return null; }
    }

    private static GraalActionEngine.Prepared prepare(GraalActionEngine.SharedIsolate isolate) {
        try { return GraalActionEngine.prepare(ExecutionLimits.defaults(), isolate); }
        catch (Exception | LinkageError e) { System.err.println("sandbox_prepare_skipped: " + e.getClass().getSimpleName()); return null; }
    }

    /** One line: the bytes up to a newline or the end of the stream; {@code null} once the stream has ended. */
    private static String readLine(InputStream stream) throws Exception {
        var line = new ByteArrayOutputStream();
        int next;
        while ((next = stream.read()) >= 0 && next != '\n') {
            if (line.size() >= MAX_REQUEST_BYTES) throw new IllegalArgumentException("Dispatch too large");
            line.write(next);
        }
        if (next < 0 && line.size() == 0) return null;
        return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(line.toByteArray())).toString();
    }

    static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
