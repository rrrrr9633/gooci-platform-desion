package io.dsh.runtime.dispatcher;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.dsh.runtime.contract.*;
import io.dsh.runtime.control.SourceValidator;
import io.dsh.runtime.persistence.DataJson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Inspects source in the existing Worker pool. Inspection never receives a data capability or an application input. */
final class WorkerSourceValidator implements SourceValidator {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final WorkerPool pool;
    // Bound cold uploads without creating another JVM pool or occupying every business execution slot.
    private final Semaphore inspecting = new Semaphore(2, true);

    WorkerSourceValidator(WorkerPool pool) { this.pool = pool; }

    @Override public void validate(String sourceName, String source) {
        boolean acquired = false;
        try {
            acquired = inspecting.tryAcquire(10, TimeUnit.SECONDS);
            if (!acquired) throw new PlatformException(ErrorCode.RESOURCE_LIMIT, "源码校验繁忙，请稍后重试",
                    Map.of("rule", "source_validation_queue"));
            UUID id = UUID.randomUUID();
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
            long now = System.currentTimeMillis();
            var envelope = new SourceValidation.Envelope(SourceValidation.OPERATION, id, sourceName, hash,
                    SourceValidation.VERSION, now, now + 30_000);
            String signed = DataJson.write(envelope);
            var result = pool.launch(id.toString(), signer -> DataJson.write(new WorkerDispatch.Request(signed,
                    signer.sign(signed), source, "{}", null)), SourceValidation.WALL_TIME_MS + 5_000,
                    WorkerSourceValidator::retiring, null);
            if (result.timedOut()) throw new PlatformException(ErrorCode.RESOURCE_LIMIT, "源码校验 Worker 超时",
                    Map.of("rule", "source_validation_timeout", "file", sourceName));
            var reply = JSON.readTree(result.stdout());
            if (reply == null || !id.toString().equals(reply.path("executionId").asText())
                    || !hash.equals(reply.path("sourceSha256").asText())
                    || !SourceValidation.VERSION.equals(reply.path("policyVersion").asText()))
                throw new IllegalStateException("Invalid source validation reply");
            if (reply.path("valid").isBoolean() && reply.path("valid").asBoolean()) return;
            var error = reply.path("error");
            String code = error.path("code").asText();
            ErrorCode category = switch (code) {
                case "INVALID_MODULE", "INVALID_RESULT", "INVALID_INPUT" -> ErrorCode.VALIDATION_ERROR;
                case "RESOURCE_LIMIT", "DEADLINE_EXCEEDED" -> ErrorCode.RESOURCE_LIMIT;
                default -> ErrorCode.INTERNAL_ERROR;
            };
            var details = new java.util.LinkedHashMap<String, String>();
            details.put("rule", "source_validation"); details.put("file", sourceName);
            details.put("code", code); details.put("policyVersion", SourceValidation.VERSION);
            if (error.path("line").isInt()) details.put("line", error.path("line").asText());
            if (error.path("column").isInt()) details.put("column", error.path("column").asText());
            throw new PlatformException(category, error.path("message").asText("源码校验失败"), details);
        } catch (PlatformException e) { throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PlatformException(ErrorCode.RESOURCE_LIMIT, "源码校验已取消", Map.of("rule", "source_validation_cancelled"));
        } catch (Exception e) {
            throw new PlatformException(ErrorCode.INTERNAL_ERROR, "源码校验 Worker 不可用", Map.of("rule", "source_validation_unavailable"));
        } finally {
            if (acquired) inspecting.release();
        }
    }

    private static boolean retiring(String line) {
        try {
            var reply = JSON.readTree(line);
            return reply == null || reply.path("retiring").asBoolean() || !reply.path("valid").isBoolean()
                    || !SourceValidation.VERSION.equals(reply.path("policyVersion").asText());
        } catch (Exception e) { return true; }
    }
}
