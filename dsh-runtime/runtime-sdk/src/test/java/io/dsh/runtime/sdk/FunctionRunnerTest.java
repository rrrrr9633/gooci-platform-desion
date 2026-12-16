package io.dsh.runtime.sdk;

import io.dsh.runtime.engine.*;
import io.dsh.runtime.persistence.ConnectionPools;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Business failure, logs and diagnostics without a data binding. Data paths are covered by remote tests. */
class FunctionRunnerTest {
    private static final String FILE = "functions/createOrder.mjs";

    private FunctionRunner.Outcome run(String source) {
        try (var pools = new ConnectionPools()) {
            return new FunctionRunner(pools).run(new FunctionRunner.Invocation(source, FILE, JsonCodec.parse("{\"quantity\":3}"),
                    new ExecutionIdentity("tenant-a", "app-a", "dev", "exec-1"),
                    java.time.ZoneId.of("Asia/Shanghai"), ExecutionLimits.defaults(), null, true, null));
        }
    }

    @Test void succeedsWithResultLogsAndDryRunFlag() {
        var outcome = run("export default (ctx, input) => { ctx.log({q: input.quantity}); return {ok: true}; }");
        assertEquals("SUCCEEDED", outcome.status());
        assertTrue(outcome.dryRun());
        assertTrue(outcome.result().get("ok").asBoolean());
        assertEquals(3, outcome.logs().getFirst().get("q").asInt());
        assertNull(outcome.error());
    }

    @Test void businessFailureCarriesCodeMessageAndLocation() {
        var outcome = run("export default (ctx, input) => {\n  ctx.log('checking');\n  if (input.quantity > 2) ctx.fail('INSUFFICIENT_STOCK', '库存不足');\n  return 1;\n}");
        assertEquals("FAILED", outcome.status());
        assertEquals("BUSINESS", outcome.error().category());
        assertEquals("INSUFFICIENT_STOCK", outcome.error().code());
        assertEquals("库存不足", outcome.error().message());
        assertEquals(3, outcome.error().location().line());
        assertEquals(FILE, outcome.error().location().file());
        assertEquals(1, outcome.logs().size(), "logs are kept on failure");
    }

    @Test void caughtBusinessFailureStillFails() {
        var outcome = run("export default (ctx) => { try { ctx.fail('NOPE', 'x'); } catch (e) { return e.code; } }");
        assertEquals("FAILED", outcome.status());
        assertEquals("NOPE", outcome.error().code());
    }

    @Test void defaultAndInvalidFailCalls() {
        assertEquals("ACTION_FAILED", run("export default (ctx) => ctx.fail()").error().code());
        var invalid = run("export default (ctx) => ctx.fail('not upper case')");
        assertEquals("SCRIPT", invalid.error().category());
        assertEquals("INVALID_FAIL_CALL", invalid.error().code());
    }

    @Test void scriptErrorsAndMissingBindingAreDiagnosed() {
        var script = run("export default (ctx, input) => {\n  return input.order.id;\n}");
        assertEquals("SCRIPT", script.error().category());
        assertEquals(2, script.error().location().line());
        var noData = run("export default (ctx) => ctx.db.select('orders')");
        assertEquals("FAILED", noData.status());
        assertTrue(noData.error().message().contains("数据绑定"), noData.error().message());
        assertEquals("MODULE", run("export default (ctx) => {").error().category());
    }
}
