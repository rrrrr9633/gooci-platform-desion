package io.dsh.runtime.api.auth;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

final class KeyMaterial {
    private KeyMaterial() {}
    static RSAPublicKey publicKey(String path) {
        try {
            var key = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(read(path, "PUBLIC KEY")));
            if (key.getModulus().bitLength() < 2048) throw new IllegalArgumentException();
            return key;
        } catch (Exception e) { throw new IllegalStateException("A valid RSA public key (minimum 2048 bits) must be configured"); }
    }
    static RSAPrivateKey privateKey(String path) {
        try {
            var key = (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(read(path, "PRIVATE KEY")));
            if (key.getModulus().bitLength() < 2048) throw new IllegalArgumentException();
            return key;
        } catch (Exception e) { throw new IllegalStateException("A valid PKCS#8 RSA private key (minimum 2048 bits) must be configured"); }
    }
    static void requirePair(RSAPrivateKey privateKey, RSAPublicKey publicKey) {
        try {
            var signature = Signature.getInstance("SHA256withRSA");
            var data = "runtime-signing-key-check".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            signature.initSign(privateKey); signature.update(data); var signed = signature.sign();
            signature.initVerify(publicKey); signature.update(data);
            if (!signature.verify(signed)) throw new IllegalArgumentException();
        } catch (Exception e) { throw new IllegalStateException("Platform signing key pair does not match"); }
    }
    private static byte[] read(String path, String label) throws Exception {
        if (path == null || path.isBlank()) throw new IllegalArgumentException();
        var pem = Files.readString(Path.of(path));
        if (!pem.contains("-----BEGIN " + label + "-----")) throw new IllegalArgumentException();
        return Base64.getDecoder().decode(pem.replace("-----BEGIN " + label + "-----", "")
                .replace("-----END " + label + "-----", "").replaceAll("\\s", ""));
    }
}
