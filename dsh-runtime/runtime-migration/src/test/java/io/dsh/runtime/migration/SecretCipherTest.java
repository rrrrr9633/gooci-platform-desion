package io.dsh.runtime.migration;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SecretCipherTest {
    @TempDir Path temporary;
    private Path key(String name) throws Exception {
        byte[] bytes = new byte[32]; new java.security.SecureRandom().nextBytes(bytes);
        Path path = temporary.resolve(name); Files.write(path, bytes);
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------")); return path;
    }
    @Test void ciphertextRequiresTheOriginalKeyAndResourceIdentity() throws Exception {
        var cipher = new SecretCipher(key("first.key"));
        String encrypted = cipher.encrypt("test-secret-value", "tenant-a:source-a");
        assertEquals("test-secret-value", cipher.decrypt(encrypted, "tenant-a:source-a"));
        assertFalse(encrypted.contains("test-secret-value"));
        assertNotEquals(encrypted, cipher.encrypt("test-secret-value", "tenant-a:source-a"));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(encrypted, "tenant-b:source-a"));
        var other = new SecretCipher(key("second.key"));
        assertThrows(IllegalStateException.class, () -> other.decrypt(encrypted, "tenant-a:source-a"));
    }
    @Test void missingOrPublicMasterKeysFailClosed() throws Exception {
        assertThrows(IllegalStateException.class, () -> new SecretCipher(temporary.resolve("absent")));
        var key = key("public.key"); Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(IllegalStateException.class, () -> new SecretCipher(key));
    }
}
