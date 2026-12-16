package io.dsh.runtime.api;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.dsh.runtime.api.auth.AuthProperties;
import io.dsh.runtime.api.auth.TokenService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class TestKeys {
    static final String CLIENT = "dsh-test";
    static final String SUBJECT_ISSUER = "https://dsh.test";
    static final String TOKEN_ENDPOINT = "https://runtime.test/oauth/token";
    static final String SUBJECT_AUDIENCE = "lowcode-token-exchange-subject";
    /** macOS sandbox profile without any network: Workers only use their stdin/stdout pipes. */
    static final String NO_NETWORK = "(version 1)(allow default)(deny network*)";
    static final Path SANDBOX_EXEC = Path.of("/usr/bin/sandbox-exec");

    /**
     * The Worker command of the integration tests. On macOS the Workers run inside a sandbox that denies all network
     * access, so every function test also proves that a Worker needs no network (it holds no credential or connection).
     */
    static java.util.List<String> workerCommand() {
        String launcher = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new java.util.ArrayList<String>();
        if (Files.isExecutable(SANDBOX_EXEC)) command.addAll(java.util.List.of(SANDBOX_EXEC.toString(), "-p", NO_NETWORK));
        command.addAll(java.util.List.of(launcher, "-Xmx256m", "--enable-native-access=ALL-UNNAMED", "-cp", classpath, "io.dsh.runtime.worker.WorkerMain"));
        return command;
    }

    static final Set<String> SCOPES = Set.of("tenant:read", "tenant:create", "member:read", "member:write", "app:read", "app:create", "app:manage", "action:execute", "datasource:manage", "schema:manage", "data:read", "data:write", "publish:call");
    final KeyPair platform = generate();
    final KeyPair client = generate();
    final KeyPair subject = generate();
    final Path directory;
    TestKeys() {
        try {
            directory = Files.createTempDirectory("dsh-runtime-auth-test-");
            byte[] master = new byte[32]; new java.security.SecureRandom().nextBytes(master);
            Files.write(directory.resolve("data-master.key"), master);
            Files.setPosixFilePermissions(directory.resolve("data-master.key"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            write("platform-private.pem", "PRIVATE KEY", platform.getPrivate().getEncoded());
            write("platform-public.pem", "PUBLIC KEY", platform.getPublic().getEncoded());
            write("client-public.pem", "PUBLIC KEY", client.getPublic().getEncoded());
            write("subject-public.pem", "PUBLIC KEY", subject.getPublic().getEncoded());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    AuthProperties properties() {
        return new AuthProperties("https://runtime.test", "lowcode-management-api", TOKEN_ENDPOINT, SUBJECT_AUDIENCE,
                path("platform-private.pem"), path("platform-public.pem"), "test-key", 120,
                Map.of(CLIENT, new AuthProperties.ServiceClient(path("client-public.pem"), "dsh", SCOPES)),
                Map.of("dsh", new AuthProperties.SubjectIssuer(SUBJECT_ISSUER, path("subject-public.pem"))));
    }
    Map<String, String> exchange(String user, UUID tenant, UUID app) {
        var form = new HashMap<String, String>();
        form.put("grant_type", TokenService.TOKEN_EXCHANGE);
        form.put("client_id", CLIENT);
        form.put("client_assertion_type", TokenService.CLIENT_ASSERTION_TYPE);
        form.put("client_assertion", assertion(client, CLIENT, CLIENT, TOKEN_ENDPOINT, Instant.now(), 60));
        form.put("subject_token_type", TokenService.JWT_TYPE);
        form.put("subject_token", assertion(subject, SUBJECT_ISSUER, user, SUBJECT_AUDIENCE, Instant.now(), 60));
        if (tenant != null) form.put("tenant_id", tenant.toString());
        if (app != null) form.put("app_id", app.toString());
        return form;
    }
    /** DSH service token request for one application's publish link (no subject). */
    Map<String, String> service(UUID tenant, UUID app) {
        var form = new HashMap<String, String>();
        form.put("grant_type", TokenService.CLIENT_CREDENTIALS);
        form.put("client_id", CLIENT);
        form.put("client_assertion_type", TokenService.CLIENT_ASSERTION_TYPE);
        form.put("client_assertion", assertion(client, CLIENT, CLIENT, TOKEN_ENDPOINT, Instant.now(), 60));
        if (tenant != null) form.put("tenant_id", tenant.toString());
        if (app != null) form.put("app_id", app.toString());
        return form;
    }
    static String assertion(KeyPair pair, String issuer, String subject, String audience, Instant issued, int ttl) {
        return sign(pair, JWSAlgorithm.RS256, JOSEObjectType.JWT, new JWTClaimsSet.Builder().issuer(issuer).subject(subject)
                .audience(audience).issueTime(Date.from(issued)).expirationTime(Date.from(issued.plusSeconds(ttl)))
                .jwtID(UUID.randomUUID().toString()).build());
    }
    static String sign(KeyPair pair, JWSAlgorithm alg, JOSEObjectType type, JWTClaimsSet claims) {
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(alg).type(type).keyID("test-key").build(), claims);
            jwt.sign(new RSASSASigner((RSAPrivateKey) pair.getPrivate())); return jwt.serialize();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    static KeyPair generate() {
        try { var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048); return generator.generateKeyPair(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    String path(String name) { return directory.resolve(name).toString(); }
    void clean() throws Exception {
        try (var files = Files.list(directory)) { for (var file : files.toList()) Files.deleteIfExists(file); }
        Files.deleteIfExists(directory);
    }
    private void write(String name, String label, byte[] content) throws Exception {
        Files.writeString(directory.resolve(name), "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(content) + "\n-----END " + label + "-----\n");
    }
}
