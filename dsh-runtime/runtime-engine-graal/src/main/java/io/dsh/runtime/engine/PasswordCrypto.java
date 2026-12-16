package io.dsh.runtime.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Bounded cryptographic primitives; no keys, host objects or arbitrary algorithms enter the guest. */
final class PasswordCrypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int ITERATIONS = 600_000;
    private static final String PREFIX = "pbkdf2-sha256$600000$";
    private static boolean prepared;
    private int calls, passwordCalls;

    /** Initializes the host password provider once, before a standby Worker accepts its first invocation. */
    static synchronized void prepare() {
        if (prepared) return;
        byte[] salt = new byte[16]; RANDOM.nextBytes(salt);
        Arrays.fill(derive("runtime-password-provider-warmup", salt), (byte) 0);
        prepared = true;
    }

    Object call(JsonNode input) {
        if (++calls > 64) throw new IllegalArgumentException("Crypto operation limit exceeded");
        String op = input.path("op").asText();
        if (op.equals("hashPassword") || op.equals("verifyPassword")) {
            if (++passwordCalls > 4) throw new IllegalArgumentException("Password operation limit exceeded");
            String password = text(input, "password", 128);
            if (op.equals("hashPassword")) {
                if (password.length() < 12) throw new IllegalArgumentException("Password must contain 12–128 characters");
                byte[] salt = new byte[16]; RANDOM.nextBytes(salt);
                return PREFIX + HexFormat.of().formatHex(salt) + "$" + HexFormat.of().formatHex(derive(password, salt));
            }
            String encoded = text(input, "hash", 160);
            if (!encoded.matches("pbkdf2-sha256\\$600000\\$[a-f0-9]{32}\\$[a-f0-9]{64}")) return false;
            String[] parts = encoded.split("\\$");
            return MessageDigest.isEqual(derive(password, HexFormat.of().parseHex(parts[2])), HexFormat.of().parseHex(parts[3]));
        }
        if (op.equals("randomToken")) {
            byte[] bytes = new byte[32]; RANDOM.nextBytes(bytes);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }
        if (op.equals("sha256")) {
            try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text(input, "value", 4096).getBytes(StandardCharsets.UTF_8))); }
            catch (java.security.GeneralSecurityException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
        }
        throw new IllegalArgumentException("Unsupported crypto operation");
    }

    private static String text(JsonNode input, String key, int max) {
        JsonNode value = input.get(key);
        if (value == null || !value.isTextual() || value.asText().length() > max) throw new IllegalArgumentException("Invalid crypto argument");
        return value.asText();
    }
    private static byte[] derive(String password, byte[] salt) {
        char[] chars = password.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(chars, salt, ITERATIONS, 256);
        Arrays.fill(chars, '\0');
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch (java.security.GeneralSecurityException e) { throw new IllegalStateException("Password hashing unavailable", e); }
        finally { spec.clearPassword(); }
    }
}
