package io.dsh.runtime.engine;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EngineDiagnosticsTest {
    private static final String FILE = "functions/createOrder.mjs";
    private final ExecutionIdentity identity = new ExecutionIdentity("tenant-a", "app-a", "dev", "exec-1");

    private ExecutionFailure fail(String module) {
        return assertThrows(ExecutionFailure.class, () -> run(module));
    }
    private ExecutionResult run(String module) {
        return new GraalActionEngine().execute(module, FILE, JsonCodec.parse("{}"), identity, ExecutionLimits.defaults(),
                ignored -> { }, HostCapability.NONE);
    }

    @Test void syntaxErrorsReportModuleLocation() {
        var failure = fail("export default function (ctx) {\n  return 1 +;\n}");
        assertEquals(ExecutionFailure.Code.INVALID_MODULE, failure.code());
        assertEquals(FILE, failure.location().file());
        assertEquals(2, failure.location().line());
        assertTrue(failure.detail().startsWith("Invalid ESM syntax"), failure.detail());
    }

    @Test void asynchronousCodeIsRejectedWithLocation() {
        var failure = fail("const a = 1;\nexport default async function () { return a; }");
        assertEquals(ExecutionFailure.Code.INVALID_RESULT, failure.code());
        assertEquals(2, failure.location().line());
    }

    @Test void scriptErrorsReportGuestMessageAndApplicationFrame() {
        var failure = fail("export default (ctx, input) => {\n  const order = null;\n  return order.id;\n}");
        assertEquals(ExecutionFailure.Code.SCRIPT_ERROR, failure.code());
        assertTrue(failure.detail().contains("TypeError"), failure.detail());
        assertEquals(FILE, failure.location().file());
        assertEquals(3, failure.location().line());
        var thrown = fail("function check(v) {\n  if (!v) throw new Error('数量必须大于 0');\n}\nexport default (ctx, input) => check(input.quantity);");
        assertTrue(thrown.detail().contains("数量必须大于 0"), thrown.detail());
        assertEquals(2, thrown.location().line());
    }

    @Test void functionsHaveNoEndUserIdentity() {
        assertTrue(run("export default (ctx) => ctx.user === undefined && !Object.isExtensible(ctx)").result().asBoolean());
    }

    @Test void rejectsUnsafeSourceNames() {
        assertThrows(IllegalArgumentException.class, () -> new GraalActionEngine().execute("export default () => 1", "../x.mjs",
                JsonCodec.parse("{}"), identity, ExecutionLimits.defaults(), ignored -> { }, HostCapability.NONE));
    }
}
