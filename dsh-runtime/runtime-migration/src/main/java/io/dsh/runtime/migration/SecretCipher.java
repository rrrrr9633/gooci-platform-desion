package io.dsh.runtime.migration;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.Base64;

/** AES-256-GCM, random nonce and identity-bound AAD; master key is outside the database. */
public final class SecretCipher {
    private final SecretKeySpec key;
    public SecretCipher(Path keyFile) {
        try {
            if (!Files.isRegularFile(keyFile, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException();
            var bytes = Files.readAllBytes(keyFile);
            if (bytes.length != 32) throw new IllegalArgumentException();
            if (Files.getFileStore(keyFile).supportsFileAttributeView("posix")) {
                var permissions = Files.getPosixFilePermissions(keyFile);
                if (permissions.stream().anyMatch(p -> p.name().startsWith("GROUP_") || p.name().startsWith("OTHERS_")))
                    throw new IllegalArgumentException();
            }
            key = new SecretKeySpec(bytes, "AES");
            java.util.Arrays.fill(bytes, (byte) 0);
        } catch (Exception e) { throw new IllegalStateException("A private 32-byte data encryption key file is required"); }
    }
    public String encrypt(String secret, String identity) {
        try {
            byte[] nonce = new byte[12]; new SecureRandom().nextBytes(nonce);
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(identity.getBytes(StandardCharsets.UTF_8));
            return "v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce) + "."
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("Credential encryption failed"); }
    }
    public String decrypt(String encrypted, String identity) {
        try {
            String[] parts = encrypted.split("\\.");
            if (parts.length != 3 || !parts[0].equals("v1")) throw new IllegalArgumentException();
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.getUrlDecoder().decode(parts[1])));
            cipher.updateAAD(identity.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(Base64.getUrlDecoder().decode(parts[2])), StandardCharsets.UTF_8);
        } catch (Exception e) { throw new IllegalStateException("Credential decryption failed"); }
    }
}
