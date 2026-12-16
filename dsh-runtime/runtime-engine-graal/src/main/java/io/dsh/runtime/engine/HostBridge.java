package io.dsh.runtime.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.graalvm.polyglot.HostAccess;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Only primitive strings cross the host boundary. No guest references escape the context. */
public final class HostBridge {
    private static final int MAX_INTEGER_DIGITS = 20, MAX_SCALE = 8;
    private final ExecutionLimits limits;
    private final Consumer<JsonNode> logSink;
    private final HostCapability capability;
    private final ZoneId zone;
    private final List<JsonNode> logs = new ArrayList<>();
    private int bytes;
    private boolean limitExceeded;
    private final PasswordCrypto crypto = new PasswordCrypto();

    HostBridge(ExecutionLimits limits, Consumer<JsonNode> logSink, HostCapability capability, ZoneId zone) {
        this.limits = limits;
        this.logSink = logSink;
        this.capability = capability;
        this.zone = zone;
    }

    @HostAccess.Export
    public String call(String operation, String payload) {
        if (limitExceeded) throw new IllegalStateException("Host resource limit exceeded");
        if ("uuid".equals(operation) && "null".equals(payload)) {
            return JsonCodec.stringify(UUID.randomUUID().toString());
        }
        if ("log".equals(operation)) {
            int length = payload.getBytes(StandardCharsets.UTF_8).length;
            if (logs.size() >= limits.maxLogEntries() || length > limits.maxLogBytes() - bytes) {
                limitExceeded = true;
                throw new IllegalStateException("Log limit exceeded");
            }
            JsonNode log = JsonCodec.parse(payload);
            bytes += length;
            logs.add(log);
            logSink.accept(log.deepCopy());
            return "null";
        }
        if (payload == null || payload.getBytes(StandardCharsets.UTF_8).length > 65536) {
            limitExceeded = true;
            throw new IllegalArgumentException("Capability payload exceeds limit");
        }
        if ("decimal".equals(operation)) return reply(() -> decimal(JsonCodec.parse(payload)));
        if ("time".equals(operation)) return reply(() -> time(JsonCodec.parse(payload)));
        if ("crypto".equals(operation)) return reply(() -> crypto.call(JsonCodec.parse(payload)));
        return capability.call(operation, payload);
    }

    List<JsonNode> logs() { return List.copyOf(logs); }
    boolean limitExceeded() { return limitExceeded; }

    /** Pure helpers report invalid arguments to the guest as ordinary script errors, not transaction failures. */
    private static String reply(java.util.function.Supplier<Object> work) {
        var result = new LinkedHashMap<String, Object>();
        try { result.put("ok", true); result.put("value", work.get()); }
        catch (RuntimeException e) {
            result.clear(); result.put("ok", false);
            result.put("message", e instanceof GuestArgument ? e.getMessage() : "参数无效");
        }
        return JsonCodec.stringify(result);
    }

    /** Exact decimal arithmetic on DECIMAL strings, matching numeric(28,8). */
    private static Object decimal(JsonNode p) {
        String op = p.path("op").asText();
        BigDecimal a = number(p.get("a"), "a");
        return switch (op) {
            case "add" -> plain(bounded(a.add(number(p.get("b"), "b"))).setScale(MAX_SCALE, RoundingMode.HALF_UP));
            case "sub" -> plain(bounded(a.subtract(number(p.get("b"), "b"))).setScale(MAX_SCALE, RoundingMode.HALF_UP));
            case "mul" -> plain(bounded(a.multiply(number(p.get("b"), "b")).setScale(MAX_SCALE, RoundingMode.HALF_UP)));
            case "div" -> {
                BigDecimal b = number(p.get("b"), "b");
                if (b.signum() == 0) throw new GuestArgument("ctx.decimal.div：除数不能为 0");
                yield bounded(a.divide(b, scale(p.get("scale"), MAX_SCALE), mode(p.get("mode")))).toPlainString();
            }
            case "round" -> bounded(a.setScale(scale(p.get("scale"), -1), mode(p.get("mode")))).toPlainString();
            case "cmp" -> a.compareTo(number(p.get("b"), "b"));
            default -> throw new GuestArgument("ctx.decimal 不支持该运算");
        };
    }

    /** Calendar helpers in the trusted tenant zone; the guest cannot choose another zone. */
    private Object time(JsonNode p) {
        String op = p.path("op").asText();
        return switch (op) {
            case "now" -> Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
            case "today" -> LocalDate.now(zone).toString();
            case "toDate" -> instant(p.get("instant")).atZone(zone).toLocalDate().toString();
            case "addDays" -> date(p.get("date")).plusDays(integer(p.get("days"), "days")).toString();
            case "addMonths" -> date(p.get("date")).plusMonths(integer(p.get("months"), "months")).toString();
            case "diffDays" -> ChronoUnit.DAYS.between(date(p.get("from")), date(p.get("to")));
            case "startOfDay" -> date(p.get("date")).atStartOfDay(zone).toInstant().toString();
            case "format" -> {
                var at = instant(p.get("instant")).atZone(zone);
                String style = p.path("style").asText("datetime");
                yield switch (style) {
                    case "date" -> at.toLocalDate().toString();
                    case "time" -> at.format(DateTimeFormatter.ofPattern("HH:mm"));
                    case "datetime" -> at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
                    default -> throw new GuestArgument("ctx.time.format 的 style 只能是 date、datetime、time");
                };
            }
            default -> throw new GuestArgument("ctx.time 不支持该操作");
        };
    }

    private static BigDecimal number(JsonNode node, String name) {
        if (node == null || node.isNull()) throw new GuestArgument("ctx.decimal 缺少参数 " + name);
        BigDecimal value;
        if (node.isTextual() && node.asText().matches("-?[0-9]{1,20}(\\.[0-9]{1,8})?")) value = new BigDecimal(node.asText());
        else if (node.isIntegralNumber() && node.canConvertToLong() && Math.abs(node.asLong()) <= 9007199254740991L) value = BigDecimal.valueOf(node.asLong());
        else throw new GuestArgument("ctx.decimal 的参数 " + name + " 需为十进制字符串（最多 20 位整数、8 位小数）或安全整数");
        return value;
    }
    private static BigDecimal bounded(BigDecimal value) {
        if (value.precision() - value.scale() > MAX_INTEGER_DIGITS) throw new GuestArgument("ctx.decimal 结果超过 20 位整数");
        return value;
    }
    private static String plain(BigDecimal value) {
        var stripped = value.stripTrailingZeros();
        return (stripped.scale() < 0 ? stripped.setScale(0) : stripped).toPlainString();
    }
    private static int scale(JsonNode node, int fallback) {
        if (node == null || node.isNull()) {
            if (fallback < 0) throw new GuestArgument("ctx.decimal.round 需要 scale");
            return fallback;
        }
        if (!node.isIntegralNumber() || node.asInt() < 0 || node.asInt() > MAX_SCALE) throw new GuestArgument("scale 需为 0–8 的整数");
        return node.asInt();
    }
    private static RoundingMode mode(JsonNode node) {
        if (node == null || node.isNull()) return RoundingMode.HALF_UP;
        return switch (node.asText()) {
            case "HALF_UP" -> RoundingMode.HALF_UP; case "HALF_EVEN" -> RoundingMode.HALF_EVEN;
            case "DOWN" -> RoundingMode.DOWN; case "UP" -> RoundingMode.UP;
            default -> throw new GuestArgument("舍入方式只能是 HALF_UP、HALF_EVEN、DOWN、UP");
        };
    }
    private static Instant instant(JsonNode node) {
        try { return java.time.OffsetDateTime.parse(node.asText()).toInstant(); }
        catch (RuntimeException e) { throw new GuestArgument("需要 ISO-8601 时间，如 2026-10-29T08:00:00Z"); }
    }
    private static LocalDate date(JsonNode node) {
        if (node == null || !node.isTextual() || !node.asText().matches("\\d{4}-\\d{2}-\\d{2}")) throw new GuestArgument("需要日期 YYYY-MM-DD");
        try { return LocalDate.parse(node.asText()); } catch (RuntimeException e) { throw new GuestArgument("需要日期 YYYY-MM-DD"); }
    }
    private static long integer(JsonNode node, String name) {
        if (node == null || !node.isIntegralNumber() || Math.abs(node.asLong()) > 1_000_000) throw new GuestArgument(name + " 需为整数");
        return node.asLong();
    }
    private static final class GuestArgument extends IllegalArgumentException {
        GuestArgument(String message) { super(message); }
    }
}
