package io.dsh.runtime.worker;

import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.contract.ExecutionEnvelope;
import io.dsh.runtime.contract.WorkerDispatch;
import io.dsh.runtime.contract.SourceValidation;
import io.dsh.runtime.engine.GraalActionEngine;
import io.dsh.runtime.engine.JsonCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Nothing from stdin is used before the signature, expiry and content hashes are verified. The Worker holds no data
 * access: host capability calls go out as {@code call} lines and are answered on stdin (here: scripted answers). One
 * process serves any application environment, up to {@code --slots} invocations at a time.
 */
class DispatchMainTest {
    private final byte[] keys = generate();
    private static final String SOURCE = "export default (ctx, input) => ({sum: input.a + input.b, user: typeof ctx.user})";
    private static final String INPUT = "{\"a\":20,\"b\":22}";
    private static final String READS = "export default (ctx) => ctx.db.get('orders', 'x').name";
    private static final String ROW = "{\"ok\":true,\"value\":{\"name\":\"from-host\"}}";

    @Test void validationUsesTheSignedRulesAndNeverRunsTheModule() throws Exception {
        String source = "throw new Error('must not run'); while(true){}; export default ctx=>ctx.db.count('orders');";
        var valid = validationRequest(source, SourceValidation.VERSION);
        var outcome = dispatch(valid, keys, true);
        assertEquals(0, outcome.exit(), outcome.output());
        var answer = JsonCodec.parse(outcome.output());
        assertTrue(answer.path("valid").asBoolean());
        assertEquals(SourceValidation.VERSION, answer.path("policyVersion").asText());
        assertEquals(DispatchMain.sha256(source), answer.path("sourceSha256").asText());
        assertFalse(answer.has("call"));
        assertFalse(answer.has("retiring"), "inspection shares the Worker without draining it");
        var async = dispatch(validationRequest("export default async()=>1;", SourceValidation.VERSION), keys, true);
        assertEquals(1, async.exit());
        assertEquals("INVALID_RESULT", JsonCodec.parse(async.output()).at("/error/code").asText());
        assertEquals(2, dispatch(validationRequest(source, "obsolete-rules"), keys, true).exit());
        var changed = new WorkerDispatch.Request(valid.envelope(), valid.signature(), source + "\n", valid.input(), null);
        assertEquals(2, dispatch(changed, keys, true).exit());
    }

    @Test void persistedRuleVersionIdentifiesTheActualParserAndGuard() throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        for (String path : List.of("vendor/acorn-8.15.0.js", "sync-guard.js")) {
            try (var stream = GraalActionEngine.class.getResourceAsStream(path)) { digest.update(stream.readAllBytes()); }
        }
        assertEquals("sync-v1-" + java.util.HexFormat.of().formatHex(digest.digest()), SourceValidation.VERSION,
                "Changing validation rules must invalidate persisted passes");
    }

    private WorkerDispatch.Request validationRequest(String source, String version) throws Exception {
        long now = System.currentTimeMillis();
        var envelope = new SourceValidation.Envelope(SourceValidation.OPERATION, UUID.randomUUID(), "functions/inspect.mjs",
                DispatchMain.sha256(source), version, now, now + 30_000);
        String text = JsonCodec.stringify(envelope);
        return new WorkerDispatch.Request(text, ExecutionEnvelope.sign(keys, text), source, "{}", null);
    }

    @Test void verifiedEnvelopeRunsAndReportsResult() throws Exception {
        var executionId = UUID.randomUUID();
        var outcome = dispatch(request(envelope(executionId, SOURCE, INPUT, System.currentTimeMillis()), SOURCE, INPUT), keys);
        assertEquals(0, outcome.exit(), outcome.output());
        var body = JsonCodec.parse(outcome.output());
        assertEquals("RETURNED", body.get("guest").asText());
        assertEquals(executionId.toString(), body.get("executionId").asText());
        assertEquals(42, body.at("/result/sum").asInt());
        assertEquals("undefined", body.at("/result/user").asText(), "functions have no platform end user");
        assertTrue(body.at("/timing/handleMs").asLong() >= 0);
        assertTrue(body.at("/retiring").asBoolean(), "without a shared isolate the process asks to be drained");
    }

    @Test void warmUpSaysReadyAndServesTheDispatch() throws Exception {
        var outcome = dispatch(request(envelope(UUID.randomUUID(), SOURCE, INPUT, System.currentTimeMillis()), SOURCE, INPUT), keys, true);
        assertEquals(0, outcome.exit(), outcome.output());
        assertTrue(outcome.ready(), "the process says it is ready before it reads stdin");
        var body = JsonCodec.parse(outcome.output());
        assertEquals(42, body.at("/result/sum").asInt());
        assertTrue(body.at("/timing/warmUpMs").asLong() > 0);
        assertTrue(body.at("/retiring").isMissingNode(), "a shared isolate keeps serving");
        // A request signed with another key is rejected: the key is the handshake's, never the request's.
        assertEquals(2, dispatch(request(envelope(UUID.randomUUID(), SOURCE, INPUT, System.currentTimeMillis()), SOURCE, INPUT), generate(), true).exit());
    }

    @Test void servesDispatchesOfAnyApplicationEnvironment() throws Exception {
        UUID tenant = UUID.randomUUID(), other = UUID.randomUUID(), app = UUID.randomUUID();
        var replies = dispatchAll(List.of(request(UUID.randomUUID(), tenant, app, SOURCE), request(UUID.randomUUID(), other, UUID.randomUUID(), SOURCE),
                request(UUID.randomUUID(), tenant, UUID.randomUUID(), SOURCE)), call -> fail("no capability call expected"));
        assertEquals(0, replies.exit());
        assertEquals(3, replies.lines().size());
        for (int i = 0; i < 3; i++) {
            var reply = replies.lines().get(i);
            assertEquals(42, reply.at("/result/sum").asInt(), reply.toString());
            assertTrue(reply.at("/retiring").isMissingNode(), "a process is not bound to an application environment");
            assertEquals(i + 1, reply.at("/timing/workerCall").asInt());
        }
    }

    @Test void slotsRunInvocationsAtOnceAndAnswersReachTheirOwnInvocation() throws Exception {
        UUID waiting = UUID.randomUUID(), quick = UUID.randomUUID();
        var held = new AtomicReference<JsonNode>();
        var quickReplied = new AtomicBoolean();
        // The waiting invocation's data call is answered only after the other one has replied: with one slot this could not
        // finish before the waiting invocation's deadline.
        var session = new Session(new String[] {"--slots", "2"}, (s, line) -> {
            if (line.has("call")) {
                held.set(line.get("call"));
                if (quickReplied.get()) s.send(answer(held.get(), ROW));
            } else if (quick.toString().equals(line.path("executionId").asText())) {
                quickReplied.set(true);
                if (held.get() != null) s.send(answer(held.get(), ROW));
            } else s.end();
        });
        session.send(request(waiting, UUID.randomUUID(), UUID.randomUUID(), READS));
        session.send(request(quick, UUID.randomUUID(), UUID.randomUUID(), SOURCE));
        assertEquals(0, session.await());
        var replies = session.replies();
        assertEquals(List.of(quick.toString(), waiting.toString()), replies.stream().map(r -> r.get("executionId").asText()).toList());
        assertEquals("from-host", replies.get(1).get("result").asText(), replies.toString());
        assertEquals(waiting.toString(), held.get().get("executionId").asText(), "every call line names its execution");
    }

    @Test void applicationFailuresAndLimitsEndOnlyTheirOwnInvocation() throws Exception {
        UUID tenant = UUID.randomUUID(), app = UUID.randomUUID(), failing = UUID.randomUUID();
        String fails = "export default (ctx) => { const row = ctx.db.get('orders', 'x'); ctx.fail('NOPE', row.name) }";
        String huge = "export default () => 'x'.repeat(70000)";
        var calls = new ArrayList<JsonNode>();
        var replies = dispatchAll(List.of(request(failing, tenant, app, fails), request(UUID.randomUUID(), tenant, app, huge),
                request(UUID.randomUUID(), tenant, app, SOURCE)), call -> {
            calls.add(call);
            return answer(call, switch (call.get("operation").asText()) {
                case "db.get" -> ROW;
                case "fail" -> "{\"ok\":false,\"code\":\"NOPE\",\"message\":\"from-host\"}";
                default -> "{\"ok\":true}";
            });
        });
        assertEquals(1, replies.exit(), "the worst status: a guest failed");
        assertEquals(3, replies.lines().size(), "neither an application failure nor a limit ends the process");
        var get = calls.get(0);
        assertEquals(failing.toString(), get.get("executionId").asText());
        assertEquals(1, get.get("seq").asInt());
        assertEquals("db.get", get.get("operation").asText());
        assertEquals("orders", JsonCodec.parse(get.get("payload").asText()).get("entity").asText());
        var fail = calls.get(1);
        assertEquals("fail", fail.get("operation").asText());
        assertEquals("from-host", JsonCodec.parse(fail.get("payload").asText()).get("message").asText(), "the answer reached the guest");
        assertEquals("FAILED", replies.lines().get(0).get("guest").asText());
        assertEquals(calls.size(), replies.lines().get(0).at("/timing/calls").asInt());
        assertEquals("LIMIT", replies.lines().get(1).at("/error/category").asText());
        for (var reply : replies.lines()) assertTrue(reply.at("/retiring").isMissingNode(), reply.toString());
        assertEquals(42, replies.lines().get(2).at("/result/sum").asInt());
    }

    @Test void aBrokenCapabilityChannelRejectsTheDispatch() throws Exception {
        String reads = "export default (ctx) => ctx.db.count('orders')";
        var replies = dispatchAll(List.of(request(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), reads)),
                call -> JsonCodec.stringify(new WorkerDispatch.AnswerLine(new WorkerDispatch.Answer(call.get("executionId").asText(),
                        call.get("seq").asLong() + 6, "{\"ok\":true,\"value\":1}"))));
        assertEquals(2, replies.exit());
        var rejected = replies.lines().getLast();
        assertEquals("INVALID_DISPATCH", rejected.at("/error/code").asText(), "an answer out of sequence is not trusted");
        assertTrue(rejected.at("/retiring").asBoolean());
        // Without any answer (end of input) the dispatch fails the same way.
        var ended = serveAll(List.of(JsonCodec.stringify(request(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), reads))));
        assertEquals(2, ended.exit());
        assertEquals("INVALID_DISPATCH", ended.lines().getLast().at("/error/code").asText());
    }

    @Test void aRejectedDispatchMakesTheProcessRefuseTheFollowingOnes() throws Exception {
        UUID tenant = UUID.randomUUID(), app = UUID.randomUUID(), forgedId = UUID.randomUUID();
        String forgedEnvelope = envelope(forgedId, tenant, app, SOURCE, INPUT, false);
        var forged = new WorkerDispatch.Request(forgedEnvelope.replace("\"dryRun\":true", "\"dryRun\":false"),
                ExecutionEnvelope.sign(keys, forgedEnvelope), SOURCE, INPUT, null);
        var replies = serveAll(List.of(JsonCodec.stringify(request(UUID.randomUUID(), tenant, app, SOURCE)), JsonCodec.stringify(forged),
                JsonCodec.stringify(request(UUID.randomUUID(), tenant, app, SOURCE))));
        assertEquals(2, replies.exit());
        assertEquals(3, replies.lines().size());
        assertEquals("RETURNED", replies.lines().get(0).get("guest").asText());
        for (var rejected : replies.lines().subList(1, 3)) {
            assertEquals("INVALID_DISPATCH", rejected.at("/error/code").asText(), rejected.toString());
            assertTrue(rejected.at("/retiring").asBoolean());
        }
        assertEquals(forgedId.toString(), replies.lines().get(1).get("executionId").asText(), "the rejection names the execution it claims");
    }

    @Test void reportsCheckedSourcesAndSkipsTheParseWhenTold() throws Exception {
        UUID tenant = UUID.randomUUID(), app = UUID.randomUUID();
        String probe = "export default () => ({promise: typeof globalThis['Pro' + 'mise'], parser: typeof acorn})";
        var replies = serveAll(List.of(
                JsonCodec.stringify(request(envelope(UUID.randomUUID(), tenant, app, probe, INPUT, false), probe, INPUT)),
                JsonCodec.stringify(request(envelope(UUID.randomUUID(), tenant, app, probe, INPUT, true), probe, INPUT))));
        assertEquals(0, replies.exit());
        var checked = replies.lines().get(0);
        assertTrue(checked.at("/sourceChecked").asBoolean());
        var trusted = replies.lines().get(1);
        assertTrue(trusted.at("/sourceChecked").isMissingNode(), "nothing new was checked");
        assertEquals("undefined", trusted.at("/result/promise").asText(), "the hardening still runs");
        assertEquals("undefined", trusted.at("/result/parser").asText());
    }

    @Test void aMissingOrMalformedHandshakeEndsTheProcess() throws Exception {
        var out = new ByteArrayOutputStream();
        String request = JsonCodec.stringify(request(envelope(UUID.randomUUID(), SOURCE, INPUT, System.currentTimeMillis()), SOURCE, INPUT));
        assertEquals(2, DispatchMain.run(new String[0], new ByteArrayInputStream(request.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8)), "a request is no handshake");
        assertEquals(2, DispatchMain.run(new String[0], new ByteArrayInputStream("{\"envelopeKey\":\"c2hvcnQ=\"}\n".getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8)), "a short key");
        assertFalse(out.toString(StandardCharsets.UTF_8).contains("sum"));
    }

    @Test void theSlotCountMustBeValid() {
        assertEquals(1, DispatchMain.slots(new String[0]));
        assertEquals(8, DispatchMain.slots(new String[] {"--slots", "8"}));
        for (var args : List.of(new String[] {"--slots", "0"}, new String[] {"--slots", "65"}, new String[] {"--slots"}, new String[] {"--port", "1"}))
            assertEquals(2, DispatchMain.run(args, new ByteArrayInputStream((handshake(keys) + "\n").getBytes(StandardCharsets.UTF_8)),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)), String.join(" ", args));
    }

    @Test void rejectsTamperingExpiryAndForeignKeys() throws Exception {
        long now = System.currentTimeMillis();
        String envelope = envelope(UUID.randomUUID(), SOURCE, INPUT, now);
        assertRejected(request(envelope, SOURCE.replace("+", "-"), INPUT), keys);
        assertRejected(request(envelope, SOURCE, "{\"a\":1,\"b\":1}"), keys);
        assertRejected(request(envelope(UUID.randomUUID(), SOURCE, INPUT, now - 120_000), SOURCE, INPUT), keys);
        assertRejected(request(envelope, SOURCE, INPUT), generate());
        var signed = request(envelope, SOURCE, INPUT);
        var forged = new WorkerDispatch.Request(envelope.replace("\"dryRun\":true", "\"dryRun\":false"), signed.signature(), SOURCE, INPUT, null);
        assertRejected(forged, keys);
        // Seed rows are inserted by the dispatcher; a Worker never takes data.
        assertRejected(new WorkerDispatch.Request(envelope, signed.signature(), SOURCE, INPUT, "{}"), keys);
        assertRejected(request(envelope(UUID.randomUUID(), SOURCE, INPUT, now, "admin"), SOURCE, INPUT), keys);
    }

    private void assertRejected(WorkerDispatch.Request request, byte[] verifier) throws Exception {
        var outcome = dispatch(request, verifier);
        assertEquals(2, outcome.exit(), outcome.output());
        var body = JsonCodec.parse(outcome.output());
        assertEquals("INVALID_DISPATCH", body.at("/error/code").asText());
        assertTrue(body.at("/retiring").asBoolean());
        assertFalse(outcome.output().contains("sum"));
    }

    private String envelope(UUID executionId, UUID tenant, UUID app, String source, String input, boolean sourceChecked) throws Exception {
        long now = System.currentTimeMillis();
        return JsonCodec.stringify(new ExecutionEnvelope(executionId, tenant, app, "dev", UUID.randomUUID(), "sum", "functions/sum.mjs",
                DispatchMain.sha256(source), DispatchMain.sha256(input), null, "dev", "Asia/Shanghai", true, 5000, now, now + 30_000, sourceChecked));
    }
    private String envelope(UUID executionId, String source, String input, long issuedAt) throws Exception {
        return envelope(executionId, source, input, issuedAt, "dev");
    }
    private String envelope(UUID executionId, String source, String input, long issuedAt, String channel) throws Exception {
        return JsonCodec.stringify(new ExecutionEnvelope(executionId, UUID.randomUUID(), UUID.randomUUID(), "dev", UUID.randomUUID(), "sum",
                "functions/sum.mjs", DispatchMain.sha256(source), DispatchMain.sha256(input), null, channel, "Asia/Shanghai", true, 5000, issuedAt, issuedAt + 30_000));
    }
    private WorkerDispatch.Request request(String envelope, String source, String input) {
        return new WorkerDispatch.Request(envelope, ExecutionEnvelope.sign(keys, envelope), source, input, null);
    }
    private WorkerDispatch.Request request(UUID executionId, UUID tenant, UUID app, String source) throws Exception {
        return request(envelope(executionId, tenant, app, source, INPUT, false), source, INPUT);
    }
    private static String answer(JsonNode call, String value) {
        return JsonCodec.stringify(new WorkerDispatch.AnswerLine(new WorkerDispatch.Answer(call.get("executionId").asText(), call.get("seq").asLong(), value)));
    }

    private record Outcome(int exit, String output, boolean ready) {}
    private record Replies(int exit, List<JsonNode> lines) {}

    /** One request on a fresh process, then the end of input. */
    private Outcome dispatch(WorkerDispatch.Request request, byte[] verifier) throws Exception { return dispatch(request, verifier, false); }
    private Outcome dispatch(WorkerDispatch.Request request, byte[] verifier, boolean warmUp) throws Exception {
        var out = new ByteArrayOutputStream();
        String[] args = {};
        int exit = DispatchMain.run(args, new ByteArrayInputStream((handshake(verifier) + "\n" + JsonCodec.stringify(request) + "\n").getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8), warmUp ? DispatchMain.warmUp(args) : null);
        var lines = out.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank()).toList();
        boolean ready = !lines.isEmpty() && lines.getFirst().equals("{\"ready\":true}");
        return new Outcome(exit, String.join("\n", ready ? lines.subList(1, lines.size()) : lines), ready);
    }

    /** All lines at once, then the end of input, on a warmed-up process with one slot; returns the replies. */
    private Replies serveAll(List<String> lines) throws Exception {
        var out = new ByteArrayOutputStream();
        String[] args = {};
        String stdin = handshake(keys) + "\n" + String.join("\n", lines) + "\n";
        int exit = DispatchMain.run(args, new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8), DispatchMain.warmUp(args));
        return new Replies(exit, out.toString(StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank()).map(JsonCodec::parse)
                .filter(node -> !node.has("ready")).toList());
    }

    /** Plays the dispatcher on a warmed-up process with one slot: each request after the previous reply, calls answered by {@code answers}. */
    private Replies dispatchAll(List<WorkerDispatch.Request> requests, Function<JsonNode, String> answers) throws Exception {
        var pending = new ArrayDeque<>(requests);
        var session = new Session(new String[0], (s, line) -> {
            if (line.has("call")) { s.send(answers.apply(line.get("call"))); return; }
            if (pending.isEmpty()) s.end(); else s.send(pending.poll());
        });
        session.send(pending.poll());
        return new Replies(session.await(), session.replies());
    }

    /**
     * A warmed-up process run against scripted dispatcher behavior: {@code handler} sees every output line (except the
     * ready line) as it is written and may send lines or end the input; it must not block.
     */
    private final class Session {
        private final Feed feed = new Feed();
        private final List<JsonNode> lines = new CopyOnWriteArrayList<>();
        private final ExecutorService runner = Executors.newSingleThreadExecutor();
        private final Future<Integer> exit;

        Session(String[] args, BiConsumer<Session, JsonNode> handler) {
            feed.send(handshake(keys));
            var out = new PrintStream(new LineSink(text -> {
                var node = JsonCodec.parse(text);
                if (node.has("ready")) return;
                lines.add(node);
                handler.accept(this, node);
            }), true, StandardCharsets.UTF_8);
            exit = runner.submit(() -> DispatchMain.run(args, feed, out, DispatchMain.warmUp(args)));
        }

        void send(Object line) { feed.send(line instanceof String text ? text : JsonCodec.stringify(line)); }
        void end() { feed.end(); }
        int await() throws Exception {
            try { return exit.get(60, TimeUnit.SECONDS); } finally { runner.shutdownNow(); }
        }
        List<JsonNode> replies() { return lines.stream().filter(node -> !node.has("call")).toList(); }
    }

    /** Lines written to the Worker's stdin while it runs; an empty chunk is the end of input. */
    private static final class Feed extends java.io.InputStream {
        private final java.util.concurrent.BlockingQueue<byte[]> chunks = new java.util.concurrent.LinkedBlockingQueue<>();
        private byte[] current = new byte[0];
        private int position;
        private boolean ended;
        void send(String line) { chunks.add((line + "\n").getBytes(StandardCharsets.UTF_8)); }
        void end() { chunks.add(new byte[0]); }
        @Override public int read() throws java.io.IOException {
            while (position >= current.length) {
                if (ended) return -1;
                try { current = chunks.take(); } catch (InterruptedException e) { throw new java.io.IOException(e); }
                position = 0;
                if (current.length == 0) { ended = true; return -1; }
            }
            return current[position++] & 0xff;
        }
        /** Never blocks for more than the current chunk: the Worker's buffered reader must not wait for the next line. */
        @Override public int read(byte[] buffer, int offset, int length) throws java.io.IOException {
            if (length == 0) return 0;
            int first = read();
            if (first < 0) return -1;
            buffer[offset] = (byte) first;
            int n = Math.min(length - 1, current.length - position);
            System.arraycopy(current, position, buffer, offset + 1, n);
            position += n;
            return n + 1;
        }
    }

    /** The Worker's stdout, split into lines. */
    private static final class LineSink extends java.io.OutputStream {
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();
        private final java.util.function.Consumer<String> lines;
        LineSink(java.util.function.Consumer<String> lines) { this.lines = lines; }
        @Override public void write(int b) {
            if (b != '\n') { line.write(b); return; }
            String text = line.toString(StandardCharsets.UTF_8);
            line.reset();
            if (!text.isBlank()) lines.accept(text);
        }
    }

    private static byte[] generate() {
        var key = new byte[ExecutionEnvelope.KEY_BYTES];
        new java.security.SecureRandom().nextBytes(key);
        return key;
    }
    private static String handshake(byte[] key) { return JsonCodec.stringify(new WorkerDispatch.Handshake(Base64.getEncoder().encodeToString(key))); }
}
