package io.dsh.runtime.worker;

import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.engine.ExecutionFailure;
import io.dsh.runtime.engine.ExecutionIdentity;
import io.dsh.runtime.engine.ExecutionLimits;
import io.dsh.runtime.engine.GraalActionEngine;
import io.dsh.runtime.engine.JsonCodec;

import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Dispatch mode (see DispatchMain), or one module and one JSON input without data access, then process exit. No HTTP server. */
public final class WorkerMain {
    private WorkerMain() { }
    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("--dispatch")) {
            // Keep stdout exclusively for the protocol lines; library logging goes to stderr.
            PrintStream protocol = System.out;
            System.setOut(System.err);
            String[] dispatchArgs = java.util.Arrays.copyOfRange(args, 1, args.length);
            // Before stdin: the Worker warms up (isolate sized for --slots) while the dispatcher may have no request for it yet.
            System.exit(DispatchMain.run(dispatchArgs, System.in, protocol, DispatchMain.warmUp(dispatchArgs)));
        }
        System.exit(run(args, System.in, System.out, System.err));
    }

    static int run(String[] args, InputStream input, PrintStream output, PrintStream diagnostics) {
        String executionId = UUID.randomUUID().toString();
        try {
            Map<String, String> options = parseOptions(args);
            executionId = options.getOrDefault("execution-id", executionId);
            var identity = new ExecutionIdentity(required(options, "tenant"), required(options, "app"),
                    required(options, "environment"), executionId);
            var limits = ExecutionLimits.defaults();
            if (options.containsKey("wall-timeout-ms")) {
                long timeout = Long.parseLong(options.get("wall-timeout-ms"));
                if (timeout < 1 || timeout > 60_000) throw new IllegalArgumentException("Timeout must be 1..60000 ms");
                limits = limits.withWallTimeMillis(timeout);
            }
            Path modulePath = Path.of(required(options, "module"));
            if (!Files.isRegularFile(modulePath, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("Module must be a regular file");
            String module;
            try (InputStream moduleStream = Files.newInputStream(modulePath)) {
                module = readBounded(moduleStream, limits.maxSourceBytes());
            }
            JsonNode request = JsonCodec.parse(readBounded(input, limits.maxInputBytes() + 1024));
            if (request == null || !request.isObject() || request.size() != 1 || !request.has("input")) {
                throw new IllegalArgumentException("Expected exactly one request field: input");
            }
            diagnostics.println(JsonCodec.stringify(Map.of("event", "execution_started", "executionId", executionId)));
            final String invocationId = executionId;
            java.util.function.Consumer<JsonNode> logSink = log -> diagnostics.println(JsonCodec.stringify(Map.of("event", "guest_log", "executionId", invocationId, "value", log)));
            // Workers never hold database credentials (M5): data access exists only in dispatch mode, through the dispatcher.
            var result = new GraalActionEngine().execute(module, request.get("input"), identity, limits, logSink);
            output.println(JsonCodec.stringify(Map.of("status", "SUCCEEDED", "executionId", executionId,
                    "result", result.result(), "logs", result.logs(), "sandbox", "UNTRUSTED")));
            return 0;
        } catch (ExecutionFailure e) {
            output.println(JsonCodec.stringify(Map.of("status", "FAILED", "executionId", executionId,
                    "error", Map.of("code", e.code().name(), "message", e.getMessage()))));
            return e.code() == ExecutionFailure.Code.SANDBOX_UNAVAILABLE ? 3 : 1;
        } catch (PlatformException e) {
            output.println(JsonCodec.stringify(Map.of("status", "FAILED", "executionId", executionId,
                    "error", Map.of("code", e.code().name(), "message", "Data action did not complete"))));
            return 1;
        } catch (Exception e) {
            output.println(JsonCodec.stringify(Map.of("status", "FAILED", "executionId", executionId,
                    "error", Map.of("code", "INVALID_LAUNCH_OR_REQUEST", "message", "Invalid worker launch or request"))));
            return 2;
        }
    }

    private static String readBounded(InputStream stream, int maximum) throws Exception {
        byte[] bytes = stream.readNBytes(maximum + 1);
        if (bytes.length > maximum) throw new IllegalArgumentException("Payload too large");
        return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }
    private static String required(Map<String, String> options, String name) {
        String value = options.get(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + name);
        return value;
    }
    private static Map<String, String> parseOptions(String[] args) {
        Set<String> allowed = Set.of("tenant", "app", "environment", "module", "execution-id", "wall-timeout-ms");
        var options = new HashMap<String, String>();
        if (args.length % 2 != 0) throw new IllegalArgumentException("Expected flag/value pairs");
        for (int i = 0; i < args.length; i += 2) {
            if (!args[i].startsWith("--")) throw new IllegalArgumentException("Invalid argument");
            String name = args[i].substring(2);
            if (!allowed.contains(name) || options.putIfAbsent(name, args[i + 1]) != null)
                throw new IllegalArgumentException("Unknown or duplicate argument");
        }
        return options;
    }
}
