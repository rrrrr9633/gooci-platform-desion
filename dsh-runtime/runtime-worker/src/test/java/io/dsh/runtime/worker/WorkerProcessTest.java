package io.dsh.runtime.worker;

import io.dsh.runtime.engine.JsonCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class WorkerProcessTest {
    @TempDir Path temporary;

    private Process launch(String module, String request, String timeout) throws Exception {
        return launch(module, request, timeout, null);
    }

    private Process launch(String module, String request, String timeout, Path stdoutFile) throws Exception {
        Path source = temporary.resolve("action-" + System.nanoTime() + ".mjs");
        Files.writeString(source, module);
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder builder = new ProcessBuilder(java, "--enable-native-access=ALL-UNNAMED", "-cp", classpath,
                WorkerMain.class.getName(), "--tenant", "tenant-a", "--app", "app-a", "--environment", "dev",
                "--module", source.toString(), "--wall-timeout-ms", timeout);
        if (stdoutFile != null) builder.redirectOutput(stdoutFile.toFile());
        Process child = builder.start();
        child.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
        child.getOutputStream().close();
        return child;
    }

    @Test void executesOneInvocationInSeparateProcessWithFixedIdentity() throws Exception {
        Process child = launch("export default (ctx,input) => ({tenant:ctx.identity.tenantId, input:input.tenantId})",
                "{\"input\":{\"tenantId\":\"attacker\"}}", "10000");
        try {
            assertTrue(child.waitFor(20, TimeUnit.SECONDS));
            String out = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String err = new String(child.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, child.exitValue(), out + err);
            var result = JsonCodec.parse(out);
            assertEquals("tenant-a", result.at("/result/tenant").asText());
            assertEquals("attacker", result.at("/result/input").asText());
            assertEquals("UNTRUSTED", result.get("sandbox").asText());
        } finally { child.destroyForcibly(); }
    }

    @Test void rejectsInputIdentityAndCodeOverrides() throws Exception {
        Process child = launch("export default () => 1", "{\"input\":{},\"tenant\":\"b\",\"source\":\"evil\"}", "10000");
        try {
            assertTrue(child.waitFor(10, TimeUnit.SECONDS));
            assertEquals(2, child.exitValue());
            assertEquals("INVALID_LAUNCH_OR_REQUEST", JsonCodec.parse(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).at("/error/code").asText());
        } finally { child.destroyForcibly(); }
    }

    @Test void internalLimitsTerminateInfiniteScript() throws Exception {
        Process child = launch("export default () => {while(true){}}", "{\"input\":null}", "1000");
        try {
            assertTrue(child.waitFor(15, TimeUnit.SECONDS));
            var result = JsonCodec.parse(new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            assertEquals("FAILED", result.get("status").asText());
            String code = result.at("/error/code").asText();
            assertTrue(code.equals("DEADLINE_EXCEEDED") || code.equals("RESOURCE_LIMIT"), result.toString());
        } finally { child.destroyForcibly(); }
    }

    @Test void supervisorCanKillRunningGuestAndNextWorkerStillWorks() {
        assertTimeoutPreemptively(Duration.ofSeconds(25), () -> {
            // destroyForcibly closes Process pipes on some JDKs. A redirected file preserves
            // evidence of any response frame even after the supervisor kills the process.
            Path killedOutput = temporary.resolve("killed-worker-output.json");
            Process child = launch("export default (ctx) => {ctx.log('loop-start'); while(true){}}",
                    "{\"input\":null}", "60000", killedOutput);
            try (var reader = new BufferedReader(new InputStreamReader(child.getErrorStream(), StandardCharsets.UTF_8));
                 var observer = Executors.newSingleThreadExecutor()) {
                var enteredGuest = observer.submit(() -> {
                    String line;
                    while ((line = reader.readLine()) != null) if (line.contains("loop-start")) return true;
                    return false;
                });
                assertTrue(enteredGuest.get(15, TimeUnit.SECONDS), "Guest must actually start before external termination");
                assertTrue(child.isAlive(), "Guest must still be running when the supervisor kills it");
                child.destroyForcibly();
                assertTrue(child.waitFor(5, TimeUnit.SECONDS));
                assertEquals(137, child.exitValue(), "Expected external SIGKILL, not an internal quota response");
                assertEquals("", Files.readString(killedOutput),
                        "Killed worker must not have emitted a normal success/failure frame");
            } finally { child.destroyForcibly(); }
            Process next = launch("export default () => 42", "{\"input\":null}", "10000");
            try {
                assertTrue(next.waitFor(15, TimeUnit.SECONDS));
                String output = new String(next.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertEquals(0, next.exitValue(), output);
                assertEquals(42, JsonCodec.parse(output).at("/result").asInt());
            } finally { next.destroyForcibly(); }
        });
    }
}
