package io.dsh.runtime.api.auth;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.control.ControlService;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Fixed local trust configuration. No token-controlled key URLs or dynamically trusted issuers. */
@Service
public class TokenService {
    public static final String TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange";
    public static final String JWT_TYPE = "urn:ietf:params:oauth:token-type:jwt";
    public static final String CLIENT_ASSERTION_TYPE = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";
    public static final String CLIENT_CREDENTIALS = "client_credentials";
    /** The only scope of a DSH service token: prod calls of one published application for its publish link. */
    public static final String PUBLISH_CALL = "publish:call";
    private static final String SERVICE_USE = "service";
    private static final Set<String> KNOWN_SCOPES = Set.of("tenant:read", "tenant:create", "member:read", "member:write", "app:read", "app:create", "app:manage", "action:execute", "datasource:manage", "schema:manage", "data:read", "data:write", PUBLISH_CALL);
    private final AuthProperties properties;
    private final ControlService control;
    private final RSAPrivateKey signingKey;
    private final RSAPublicKey verifyingKey;
    private final Map<String, RSAPublicKey> clientKeys = new HashMap<>();
    private final Map<String, RSAPublicKey> subjectKeys = new HashMap<>();
    /**
     * Access tokens of this runtime whose signature and claims were verified, by SHA-256 of the token text, until they
     * expire: an RSA verification and a JSON parse per request are skipped. Authorization is still read per request.
     */
    private final Map<String, Verified> verified = new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_VERIFIED = 20_000;
    private record Verified(JWTClaimsSet claims, long expiresAtMillis) {}

    public TokenService(AuthProperties properties, ControlService control) {
        this.properties = properties;
        this.control = control;
        requiredConfig(properties.issuer()); requiredConfig(properties.audience());
        requiredConfig(properties.tokenEndpointAudience()); requiredConfig(properties.subjectAudience());
        requiredConfig(properties.signingKeyId());
        if (Set.of(properties.audience(), properties.tokenEndpointAudience(), properties.subjectAudience()).size() != 3)
            throw new IllegalStateException("Token audiences must be distinct");
        if (properties.accessTokenTtlSeconds() < 30 || properties.accessTokenTtlSeconds() > 300)
            throw new IllegalStateException("Access token TTL must be between 30 and 300 seconds");
        if (properties.clients() == null || properties.clients().isEmpty() || properties.subjectIssuers() == null)
            throw new IllegalStateException("At least one explicitly trusted service and subject issuer must be configured");
        signingKey = KeyMaterial.privateKey(properties.signingPrivateKeyPath());
        verifyingKey = KeyMaterial.publicKey(properties.signingPublicKeyPath());
        KeyMaterial.requirePair(signingKey, verifyingKey);
        properties.subjectIssuers().forEach((name, issuer) -> {
            requiredConfig(issuer.issuer());
            subjectKeys.put(name, KeyMaterial.publicKey(issuer.publicKeyPath()));
        });
        properties.clients().forEach((id, client) -> {
            if (id.isBlank() || !subjectKeys.containsKey(client.subjectIssuer()) || client.allowedScopes() == null
                    || client.allowedScopes().isEmpty() || !KNOWN_SCOPES.containsAll(client.allowedScopes()))
                throw new IllegalStateException("Invalid service client trust configuration");
            clientKeys.put(id, KeyMaterial.publicKey(client.publicKeyPath()));
        });
    }

    public TokenResponse exchange(Map<String, String> form) {
        if (CLIENT_CREDENTIALS.equals(form.get("grant_type"))) return serviceToken(form);
        if (!TOKEN_EXCHANGE.equals(form.get("grant_type"))) throw new OAuthFailure("unsupported_grant_type", 400);
        if (!JWT_TYPE.equals(form.get("subject_token_type"))) throw new OAuthFailure("invalid_request", 400);
        if (!CLIENT_ASSERTION_TYPE.equals(form.get("client_assertion_type"))) throw new OAuthFailure("invalid_client", 401);
        if (form.containsKey("requested_token_type") && !"urn:ietf:params:oauth:token-type:access_token".equals(form.get("requested_token_type")))
            throw new OAuthFailure("invalid_request", 400);
        // This endpoint exposes one management resource only; arbitrary audience/resource exchange is forbidden.
        if (form.containsKey("audience") && !properties.audience().equals(form.get("audience"))) throw new OAuthFailure("invalid_target", 400);
        if (form.containsKey("resource")) throw new OAuthFailure("invalid_target", 400);
        String clientId = form.get("client_id");
        var client = clientId == null ? null : properties.clients().get(clientId);
        if (client == null) throw new OAuthFailure("invalid_client", 401);
        JWTClaimsSet serviceAssertion;
        try {
            serviceAssertion = verifyAssertion(form.get("client_assertion"), clientKeys.get(clientId), clientId, properties.tokenEndpointAudience());
            if (!clientId.equals(serviceAssertion.getSubject())) throw new IllegalArgumentException();
        } catch (Exception e) { throw new OAuthFailure("invalid_client", 401); }
        JWTClaimsSet subjectAssertion;
        try {
            var issuer = properties.subjectIssuers().get(client.subjectIssuer());
            subjectAssertion = verifyAssertion(form.get("subject_token"), subjectKeys.get(client.subjectIssuer()), issuer.issuer(), properties.subjectAudience());
            if (subjectAssertion.getSubject() == null || subjectAssertion.getSubject().isBlank() || subjectAssertion.getSubject().length() > 255)
                throw new IllegalArgumentException();
        } catch (Exception e) { throw new OAuthFailure("invalid_grant", 400); }
        if (!control.consumeAssertion("service:" + clientId, serviceAssertion.getJWTID(), serviceAssertion.getExpirationTime().toInstant()))
            throw new OAuthFailure("invalid_client", 401);
        if (!control.consumeAssertion("subject:" + subjectAssertion.getIssuer(), subjectAssertion.getJWTID(), subjectAssertion.getExpirationTime().toInstant()))
            throw new OAuthFailure("invalid_grant", 400);
        UUID tenantId = selector(form.get("tenant_id"));
        UUID appId = selector(form.get("app_id"));
        if (appId != null && tenantId == null) throw new OAuthFailure("invalid_target", 400);
        UUID principalId = control.ensurePrincipal(subjectAssertion.getIssuer(), subjectAssertion.getSubject(), displayName(subjectAssertion.getSubject()));
        if (!control.isPrincipalActive(principalId)) throw new OAuthFailure("invalid_grant", 400);
        Set<String> permitted;
        try { permitted = new HashSet<>(control.resolveGrant(principalId, tenantId, appId)); }
        catch (PlatformException e) { throw new OAuthFailure("invalid_target", 400); }
        permitted.retainAll(client.allowedScopes());
        String requested = form.get("scope");
        Set<String> granted;
        if (requested == null || requested.isBlank()) granted = permitted;
        else {
            if (requested.length() > 1024) throw new OAuthFailure("invalid_scope", 400);
            granted = new HashSet<>(Arrays.asList(requested.trim().split("\\s+")));
            if (!permitted.containsAll(granted)) throw new OAuthFailure("invalid_scope", 400);
        }
        if (granted.isEmpty()) throw new OAuthFailure("invalid_scope", 400);
        return issue(principalId, clientId, tenantId, appId, granted);
    }

    /**
     * DSH service token for publish links: {@code client_credentials} with the service's {@code private_key_jwt}
     * assertion only (no subject), for one active application. The token has no principal and only
     * {@link #PUBLISH_CALL}; it cannot use any developer or management endpoint.
     */
    private TokenResponse serviceToken(Map<String, String> form) {
        if (!CLIENT_ASSERTION_TYPE.equals(form.get("client_assertion_type"))) throw new OAuthFailure("invalid_client", 401);
        if (form.containsKey("subject_token") || form.containsKey("subject_token_type") || form.containsKey("resource")
                || (form.containsKey("requested_token_type") && !"urn:ietf:params:oauth:token-type:access_token".equals(form.get("requested_token_type"))))
            throw new OAuthFailure("invalid_request", 400);
        if (form.containsKey("audience") && !properties.audience().equals(form.get("audience"))) throw new OAuthFailure("invalid_target", 400);
        String clientId = form.get("client_id");
        var client = clientId == null ? null : properties.clients().get(clientId);
        if (client == null) throw new OAuthFailure("invalid_client", 401);
        JWTClaimsSet serviceAssertion;
        try {
            serviceAssertion = verifyAssertion(form.get("client_assertion"), clientKeys.get(clientId), clientId, properties.tokenEndpointAudience());
            if (!clientId.equals(serviceAssertion.getSubject())) throw new IllegalArgumentException();
        } catch (Exception e) { throw new OAuthFailure("invalid_client", 401); }
        String scope = form.get("scope");
        if ((scope != null && !scope.isBlank() && !PUBLISH_CALL.equals(scope.trim())) || !client.allowedScopes().contains(PUBLISH_CALL))
            throw new OAuthFailure("invalid_scope", 400);
        UUID tenantId = selector(form.get("tenant_id"));
        UUID appId = selector(form.get("app_id"));
        if (tenantId == null || appId == null) throw new OAuthFailure("invalid_target", 400);
        if (!control.consumeAssertion("service:" + clientId, serviceAssertion.getJWTID(), serviceAssertion.getExpirationTime().toInstant()))
            throw new OAuthFailure("invalid_client", 401);
        if (!control.isAppActive(tenantId, appId)) throw new OAuthFailure("invalid_target", 400);
        try {
            var now = Instant.now();
            var claims = new JWTClaimsSet.Builder().issuer(properties.issuer()).subject(SERVICE_USE + ":" + clientId)
                    .audience(properties.audience()).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(properties.accessTokenTtlSeconds())))
                    .jwtID(UUID.randomUUID().toString()).claim("client_id", clientId).claim("token_use", SERVICE_USE).claim("scope", PUBLISH_CALL)
                    .claim("tenant_id", tenantId.toString()).claim("app_id", appId.toString()).build();
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(new JOSEObjectType("at+jwt"))
                    .keyID(properties.signingKeyId()).build(), claims);
            jwt.sign(new RSASSASigner(signingKey));
            return new TokenResponse(jwt.serialize(), "urn:ietf:params:oauth:token-type:access_token", "Bearer", properties.accessTokenTtlSeconds(), PUBLISH_CALL);
        } catch (Exception e) { throw new PlatformException(ErrorCode.INTERNAL_ERROR, "Token issuance failed"); }
    }

    public RequestActor authenticate(String encoded) {
        try {
            var claims = verifiedAccessToken(encoded);
            if (claims.getClaim("token_use") != null) return serviceActor(claims);
            UUID principalId = UUID.fromString(claims.getSubject());
            String clientId = claims.getStringClaim("client_id");
            var client = properties.clients().get(clientId);
            var actorClaim = claims.getJSONObjectClaim("act");
            if (client == null || actorClaim == null || !clientId.equals(actorClaim.get("sub")))
                throw new IllegalArgumentException();
            UUID tenantId = nullableUuid(claims.getStringClaim("tenant_id"));
            UUID appId = nullableUuid(claims.getStringClaim("app_id"));
            if (appId != null && tenantId == null) throw new IllegalArgumentException();
            String scope = claims.getStringClaim("scope");
            if (scope == null || scope.isBlank()) throw new IllegalArgumentException();
            var effective = new HashSet<>(Arrays.asList(scope.split(" ")));
            if (!KNOWN_SCOPES.containsAll(effective)) throw new IllegalArgumentException();
            effective.retainAll(client.allowedScopes());
            // Re-read the principal, membership and grants on EVERY HTTP request, so revocations take effect immediately.
            var access = control.resolveAccess(principalId, tenantId, appId);
            effective.retainAll(access.scopes());
            return new RequestActor(principalId, clientId, tenantId, appId, effective, access.verified());
        } catch (PlatformException e) {
            if (e.code() == ErrorCode.UNAUTHENTICATED || e.code() == ErrorCode.FORBIDDEN || e.code() == ErrorCode.NOT_FOUND)
                throw new PlatformException(ErrorCode.UNAUTHENTICATED, "Authentication required");
            throw e;
        } catch (com.nimbusds.jose.JOSEException | java.text.ParseException | IllegalArgumentException e) {
            throw new PlatformException(ErrorCode.UNAUTHENTICATED, "Authentication required");
        }
    }

    /** The claims of a valid access token of this runtime: signature, type, key, issuer, audience and lifetime checked. */
    private JWTClaimsSet verifiedAccessToken(String encoded) throws com.nimbusds.jose.JOSEException, java.text.ParseException {
        if (encoded == null || encoded.length() > 16384) throw new IllegalArgumentException();
        String key;
        try {
            key = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(encoded.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        long now = System.currentTimeMillis();
        var hit = verified.get(key);
        if (hit != null) {
            if (hit.expiresAtMillis() > now) return hit.claims();
            verified.remove(key);
        }
        var jwt = parse(encoded);
        if (!new JOSEObjectType("at+jwt").equals(jwt.getHeader().getType()) || !properties.signingKeyId().equals(jwt.getHeader().getKeyID()))
            throw new IllegalArgumentException();
        if (!jwt.verify(new RSASSAVerifier(verifyingKey))) throw new IllegalArgumentException();
        var claims = jwt.getJWTClaimsSet();
        validateClaims(claims, properties.issuer(), properties.audience(), properties.accessTokenTtlSeconds());
        if (verified.size() >= MAX_VERIFIED) {
            verified.values().removeIf(v -> v.expiresAtMillis() <= now);
            if (verified.size() >= MAX_VERIFIED) verified.clear();
        }
        verified.put(key, new Verified(claims, claims.getExpirationTime().getTime()));
        return claims;
    }

    /** A service token: no principal, exactly publish:call, and an application that is still active. */
    private RequestActor serviceActor(JWTClaimsSet claims) throws java.text.ParseException {
        String clientId = claims.getStringClaim("client_id");
        var client = clientId == null ? null : properties.clients().get(clientId);
        if (client == null || !SERVICE_USE.equals(claims.getStringClaim("token_use")) || !(SERVICE_USE + ":" + clientId).equals(claims.getSubject())
                || claims.getClaim("act") != null || !PUBLISH_CALL.equals(claims.getStringClaim("scope")) || !client.allowedScopes().contains(PUBLISH_CALL))
            throw new IllegalArgumentException();
        String tenant = claims.getStringClaim("tenant_id"), app = claims.getStringClaim("app_id");
        if (tenant == null || app == null) throw new IllegalArgumentException();
        UUID tenantId = UUID.fromString(tenant), appId = UUID.fromString(app);
        // Re-checked on every request: a deactivated application or tenant stops its links immediately.
        if (!control.isAppActive(tenantId, appId)) throw new IllegalArgumentException();
        return new RequestActor(null, clientId, tenantId, appId, Set.of(PUBLISH_CALL), new RequestActor.Verified(null, null));
    }

    private TokenResponse issue(UUID principalId, String clientId, UUID tenantId, UUID appId, Set<String> scopes) {
        try {
            var now = Instant.now();
            String scope = String.join(" ", scopes.stream().sorted().toList());
            var builder = new JWTClaimsSet.Builder().issuer(properties.issuer()).subject(principalId.toString())
                    .audience(properties.audience()).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(properties.accessTokenTtlSeconds())))
                    .jwtID(UUID.randomUUID().toString()).claim("client_id", clientId).claim("act", Map.of("sub", clientId)).claim("scope", scope);
            if (tenantId != null) builder.claim("tenant_id", tenantId.toString());
            if (appId != null) builder.claim("app_id", appId.toString());
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(new JOSEObjectType("at+jwt"))
                    .keyID(properties.signingKeyId()).build(), builder.build());
            jwt.sign(new RSASSASigner(signingKey));
            return new TokenResponse(jwt.serialize(), "urn:ietf:params:oauth:token-type:access_token", "Bearer", properties.accessTokenTtlSeconds(), scope);
        } catch (Exception e) { throw new PlatformException(ErrorCode.INTERNAL_ERROR, "Token issuance failed"); }
    }
    private static JWTClaimsSet verifyAssertion(String encoded, RSAPublicKey key, String issuer, String audience) throws Exception {
        var jwt = parse(encoded);
        var type = jwt.getHeader().getType();
        if (type != null && !JOSEObjectType.JWT.equals(type)) throw new IllegalArgumentException();
        if (!jwt.verify(new RSASSAVerifier(key))) throw new IllegalArgumentException();
        var claims = jwt.getJWTClaimsSet();
        validateClaims(claims, issuer, audience, 60);
        return claims;
    }
    private static SignedJWT parse(String encoded) throws java.text.ParseException {
        if (encoded == null || encoded.length() > 16384) throw new IllegalArgumentException();
        var jwt = SignedJWT.parse(encoded);
        if (!JWSAlgorithm.RS256.equals(jwt.getHeader().getAlgorithm()) || jwt.getHeader().getCriticalParams() != null)
            throw new IllegalArgumentException();
        return jwt;
    }
    private static void validateClaims(JWTClaimsSet claims, String issuer, String audience, int maximumTtl) {
        Instant now = Instant.now();
        if (!issuer.equals(claims.getIssuer()) || !java.util.List.of(audience).equals(claims.getAudience())
                || claims.getIssueTime() == null || claims.getExpirationTime() == null || claims.getJWTID() == null
                || claims.getJWTID().isBlank() || claims.getJWTID().length() > 255) throw new IllegalArgumentException();
        Instant issued = claims.getIssueTime().toInstant();
        Instant expiry = claims.getExpirationTime().toInstant();
        if (issued.isAfter(now.plusSeconds(5)) || !expiry.isAfter(now) || !expiry.isAfter(issued)
                || expiry.isAfter(issued.plusSeconds(maximumTtl)) || issued.isBefore(now.minusSeconds(maximumTtl + 5L))
                || (claims.getNotBeforeTime() != null && claims.getNotBeforeTime().toInstant().isAfter(now.plusSeconds(5))))
            throw new IllegalArgumentException();
    }
    private static String displayName(String subject) {
        if (subject.length() <= 160) return subject;
        int end = Character.isHighSurrogate(subject.charAt(159)) && Character.isLowSurrogate(subject.charAt(160)) ? 159 : 160;
        return subject.substring(0, end);
    }
    private static UUID selector(String value) {
        try { return nullableUuid(value); } catch (IllegalArgumentException e) { throw new OAuthFailure("invalid_target", 400); }
    }
    private static UUID nullableUuid(String value) { return value == null || value.isBlank() ? null : UUID.fromString(value); }
    private static void requiredConfig(String value) { if (value == null || value.isBlank()) throw new IllegalStateException("Explicit authentication configuration is required"); }
    public record TokenResponse(String access_token, String issued_token_type, String token_type, int expires_in, String scope) {}
}
