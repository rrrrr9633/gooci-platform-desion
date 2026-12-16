package io.dsh.runtime.engine;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PasswordCryptoTest {
    private Object call(PasswordCrypto crypto, Map<String, Object> input) { return crypto.call(JsonCodec.parse(JsonCodec.stringify(input))); }

    @Test void matchesTheUtf8Pbkdf2FormatUsedByTheAdministratorSetup() {
        var crypto = new PasswordCrypto();
        String hash = "pbkdf2-sha256$600000$00112233445566778899aabbccddeeff$5e6bb29aa4571769de101cbb6b14e327953b569ad130dfc74b0fc1e321d84245";
        assertEquals(true, call(crypto, Map.of("op", "verifyPassword", "password", "跨语言密码-test-123", "hash", hash)));
        assertEquals(false, call(crypto, Map.of("op", "verifyPassword", "password", "wrong-password", "hash", hash)));
        assertEquals(false, call(crypto, Map.of("op", "verifyPassword", "password", "wrong-password", "hash", hash.replace("600000", "999999999"))));
    }

    @Test void saltsPasswordsAndBoundsExpensiveOperations() {
        var crypto = new PasswordCrypto();
        var input = Map.<String, Object>of("op", "hashPassword", "password", "a-long-test-password");
        String first = (String) call(crypto, input), second = (String) call(crypto, input);
        assertNotEquals(first, second);
        assertTrue(first.matches("pbkdf2-sha256\\$600000\\$[a-f0-9]{32}\\$[a-f0-9]{64}"));
        assertEquals(true, call(crypto, Map.of("op", "verifyPassword", "password", "a-long-test-password", "hash", first)));
        call(crypto, input);
        assertThrows(IllegalArgumentException.class, () -> call(crypto, input));
        assertThrows(IllegalArgumentException.class, () -> call(new PasswordCrypto(), Map.of("op", "hashPassword", "password", "short")));
    }

    @Test void exposesOnlyFrozenBoundedHelpersInsideTheGuest() {
        var engine = new GraalActionEngine();
        var result = engine.execute("""
            export default function(ctx) {
              const a = ctx.crypto.randomToken(), b = ctx.crypto.randomToken();
              return {different: a !== b, length: a.length, hash: ctx.crypto.sha256('abc'), frozen: Object.isFrozen(ctx.crypto)};
            }
            """, JsonCodec.parse("{}"), new ExecutionIdentity("test", "app", "dev", "crypto-test"), ExecutionLimits.defaults());
        assertTrue(result.result().get("different").asBoolean());
        assertEquals(43, result.result().get("length").asInt());
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", result.result().get("hash").asText());
        assertTrue(result.result().get("frozen").asBoolean());
    }

    @Test void preparedWorkerHashesAndVerifiesPasswordsWithinTheDefaultBudget() {
        var limits = ExecutionLimits.defaults();
        try (var prepared = GraalActionEngine.prepare(limits)) {
            var result = new GraalActionEngine(prepared).execute("""
                export default function(ctx) {
                  const hash = ctx.crypto.hashPassword('prepared-worker-password');
                  return {valid: ctx.crypto.verifyPassword('prepared-worker-password', hash)};
                }
                """, JsonCodec.parse("{}"), new ExecutionIdentity("test", "app", "dev", "prepared-password"), limits);
            assertTrue(result.result().get("valid").asBoolean());
        }
    }
}
