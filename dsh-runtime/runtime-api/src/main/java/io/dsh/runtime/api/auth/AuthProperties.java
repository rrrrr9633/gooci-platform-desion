package io.dsh.runtime.api.auth;

import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("runtime.auth")
public record AuthProperties(String issuer, String audience, String tokenEndpointAudience,
        String subjectAudience, String signingPrivateKeyPath, String signingPublicKeyPath,
        String signingKeyId, int accessTokenTtlSeconds, Map<String, ServiceClient> clients,
        Map<String, SubjectIssuer> subjectIssuers) {
    public record ServiceClient(String publicKeyPath, String subjectIssuer, Set<String> allowedScopes) {}
    public record SubjectIssuer(String issuer, String publicKeyPath) {}
}
