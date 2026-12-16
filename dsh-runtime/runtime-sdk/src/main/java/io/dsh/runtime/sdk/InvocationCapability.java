package io.dsh.runtime.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.engine.HostCapability;
import io.dsh.runtime.persistence.BusinessSession;
import io.dsh.runtime.persistence.DataJson;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Host capability for application functions: business failure, diagnostic locations and, when the app has a data
 * binding, the transactional data bridge. Failures are latched in the journal; guest code cannot undo them.
 */
final class InvocationCapability implements HostCapability {
    static final String DEFAULT_FAIL_CODE = "ACTION_FAILED";
    private final TransactionCapability data;
    private final BusinessSession session;
    private final InvocationJournal journal;
    private final String sourceName;

    InvocationCapability(BusinessSession session, InvocationJournal journal, String sourceName) {
        this.session = session; this.journal = journal; this.sourceName = sourceName;
        this.data = session == null ? null : new TransactionCapability(session, journal);
    }

    @Override public String call(String operation, String payload) {
        if (operation.equals("fail")) return fail(payload);
        if (operation.equals("diag.location")) { locate(payload); return DataJson.write(Map.of("ok", true)); }
        if (data != null) return data.call(operation, payload);
        var reply = new LinkedHashMap<String, Object>();
        reply.put("ok", false); reply.put("code", "NOT_FOUND"); reply.put("message", "当前应用在此环境没有数据绑定");
        return DataJson.write(reply);
    }

    private String fail(String payload) {
        if (session != null) session.fail();
        // "null" is the bootstrap's internal poison after a broken data call; the real error is thrown separately.
        if (payload == null || payload.equals("null")) return DataJson.write(Map.of("ok", false, "code", "TRANSACTION_ABORTED"));
        String code = null, message = null; boolean valid = true;
        try {
            JsonNode node = DataJson.MAPPER.readTree(payload);
            JsonNode c = node.get("code"), m = node.get("message");
            if (c != null && !c.isNull()) { if (c.isTextual() && c.asText().matches("[A-Z][A-Z0-9_]{1,63}")) code = c.asText(); else valid = false; }
            if (m != null && !m.isNull()) { if (m.isTextual() && m.asText().length() <= 500) message = m.asText(); else valid = false; }
        } catch (Exception e) { valid = false; }
        InvocationJournal.Diagnostic diagnostic = valid
                ? new InvocationJournal.Diagnostic("BUSINESS", code == null ? DEFAULT_FAIL_CODE : code, message, "ctx.fail", null, null, null, null, null, null)
                : new InvocationJournal.Diagnostic("SCRIPT", "INVALID_FAIL_CALL", "ctx.fail(code, message) 的参数无效", "ctx.fail", null, null, "arguments", null,
                        "code 为大写字母、数字或下划线（2–64 位），message 为最多 500 字符的字符串", null);
        journal.businessFailure(diagnostic);
        var reply = new LinkedHashMap<String, Object>();
        reply.put("ok", false); reply.put("code", diagnostic.code());
        if (diagnostic.message() != null) reply.put("message", diagnostic.message());
        return DataJson.write(reply);
    }

    private void locate(String payload) {
        try {
            JsonNode node = DataJson.MAPPER.readTree(payload);
            int line = node.path("line").asInt(-1), column = node.path("column").asInt(-1);
            if (line > 0 && column > 0 && line < 10_000_000 && column < 10_000_000)
                journal.locate(new InvocationJournal.Location(sourceName, line, column));
        } catch (Exception ignored) {
            // Advisory guest input; ignore malformed reports.
        }
    }
}
