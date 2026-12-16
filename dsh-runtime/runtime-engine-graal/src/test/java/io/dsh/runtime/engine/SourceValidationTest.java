package io.dsh.runtime.engine;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SourceValidationTest {
    private static final ExecutionIdentity ID = new ExecutionIdentity("validation-test", "app-test", "dev", "execution-test");

    @Test void largeModuleValidationDoesNotSpendTheBusinessStatementBudget() {
        var source = new StringBuilder("export default () => 42;\n");
        for (int i = 0; i < 450; i++) source.append("function f").append(i)
                .append("(x){const values=[x,1,2].map(v=>v*2);return values.reduce((a,b)=>a+b,0);}\n");
        String module = source.toString();
        var limits = ExecutionLimits.defaults();
        try (var isolate = GraalActionEngine.isolate(limits, 8)) {
            var unchecked = new GraalActionEngine(GraalActionEngine.prepare(limits, isolate), false, isolate);
            var oldFailure = assertThrows(ExecutionFailure.class, () -> unchecked.execute(module, JsonCodec.parse("{}"), ID, limits));
            assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT, oldFailure.code());
            assertFalse(unchecked.sourceVerified());
            new GraalActionEngine(null, false, isolate).validateSource(module, "functions/large.mjs");
            var checked = new GraalActionEngine(GraalActionEngine.prepare(limits, isolate), true, isolate);
            assertEquals(42, checked.execute(module, JsonCodec.parse("{}"), ID, limits).result().asInt());
            var busy = "export default () => {while(true){}}";
            new GraalActionEngine(null, false, isolate).validateSource(busy, "functions/busy.mjs");
            var limited = new GraalActionEngine(GraalActionEngine.prepare(limits, isolate), true, isolate);
            assertEquals(ExecutionFailure.Code.RESOURCE_LIMIT,
                    assertThrows(ExecutionFailure.class, () -> limited.execute(busy, JsonCodec.parse("{}"), ID, limits)).code());
        }
    }

    @Test void inspectionNeverEvaluatesTopLevelCodeAndRejectsUnsupportedSyntax() {
        try (var isolate = GraalActionEngine.isolate(ExecutionLimits.defaults(), 8)) {
            var checker = new GraalActionEngine(null, false, isolate);
            checker.validateSource("throw new Error('must not execute'); while(true){}; export default ctx=>ctx.db.count('orders');", "functions/static.mjs");
            for (String source : new String[]{"export default async()=>1;", "export default()=>Promise.resolve(1);",
                    "import x from 'node:fs'; export default()=>1;", "export default()=>1+;"}) {
                var failure = assertThrows(ExecutionFailure.class, () -> checker.validateSource(source, "functions/invalid.mjs"));
                assertTrue(failure.code() == ExecutionFailure.Code.INVALID_MODULE || failure.code() == ExecutionFailure.Code.INVALID_RESULT);
            }
            checker.validateSource("export default()=>1;", "functions/after.mjs");
        }
    }
}
