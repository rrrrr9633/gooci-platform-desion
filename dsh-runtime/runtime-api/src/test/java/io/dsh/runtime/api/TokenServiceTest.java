package io.dsh.runtime.api;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.SignedJWT;
import io.dsh.runtime.api.auth.AuthProperties;
import io.dsh.runtime.api.auth.OAuthFailure;
import io.dsh.runtime.api.auth.TokenService;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.control.ControlService;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.springframework.dao.DataAccessResourceFailureException;

class TokenServiceTest {
    private TestKeys keys;
    private ControlService control;
    private TokenService tokens;
    private final UUID principal = UUID.randomUUID();
    @BeforeEach void prepare() {
        keys = new TestKeys(); control = mock(ControlService.class);
        when(control.ensurePrincipal(anyString(), anyString(), anyString())).thenReturn(principal);
        when(control.isPrincipalActive(principal)).thenReturn(true);
        when(control.resolveGrant(eq(principal), nullable(UUID.class), nullable(UUID.class))).thenReturn(Set.of("tenant:read", "tenant:create"));
        // Authentication reads the principal and grants in one call; keep the two stubs above as its source of truth.
        when(control.resolveAccess(any(UUID.class), nullable(UUID.class), nullable(UUID.class))).thenAnswer(invocation -> {
            UUID who = invocation.getArgument(0);
            if (!control.isPrincipalActive(who)) throw new PlatformException(io.dsh.runtime.contract.ErrorCode.UNAUTHENTICATED, "inactive");
            return new ControlService.Access(control.resolveGrant(who, invocation.getArgument(1), invocation.getArgument(2)), null);
        });
        var seen = new HashSet<String>();
        when(control.consumeAssertion(anyString(), anyString(), any())).thenAnswer(invocation -> seen.add(invocation.getArgument(0) + ":" + invocation.getArgument(1)));
        tokens = new TokenService(keys.properties(), control);
    }
    @AfterEach void clean() throws Exception { keys.clean(); }
    @Test void validExchangeIssuesRestrictedTokenAndAuthenticates() throws Exception {
        var response = tokens.exchange(keys.exchange("alice", null, null));
        var actor = tokens.authenticate(response.access_token());
        assertEquals(principal, actor.principalId()); assertNull(actor.tenantId());
        assertEquals(Set.of("tenant:read", "tenant:create"), actor.scopes());
        assertEquals("lowcode-management-api", SignedJWT.parse(response.access_token()).getJWTClaimsSet().getAudience().getFirst());
    }
    @Test void serviceAndSubjectAreIndependentlyVerified() {
        var request = keys.exchange("alice", null, null);
        request.put("client_assertion", TestKeys.assertion(keys.subject, TestKeys.CLIENT, TestKeys.CLIENT, TestKeys.TOKEN_ENDPOINT, Instant.now(), 60));
        assertEquals("invalid_client", assertThrows(OAuthFailure.class, () -> tokens.exchange(request)).code());
        var second = keys.exchange("alice", null, null);
        second.put("subject_token", TestKeys.assertion(keys.client, TestKeys.SUBJECT_ISSUER, "alice", TestKeys.SUBJECT_AUDIENCE, Instant.now(), 60));
        assertEquals("invalid_grant", assertThrows(OAuthFailure.class, () -> tokens.exchange(second)).code());
        verify(control, never()).ensurePrincipal(anyString(), anyString(), anyString());
    }
    @Test void wrongAudienceIssuerExpiredAndLongLivedAssertionsAreRejected() {
        for (String encoded : java.util.List.of(
                TestKeys.assertion(keys.subject, TestKeys.SUBJECT_ISSUER, "alice", TestKeys.TOKEN_ENDPOINT, Instant.now(), 60),
                TestKeys.assertion(keys.subject, "https://attacker.test", "alice", TestKeys.SUBJECT_AUDIENCE, Instant.now(), 60),
                TestKeys.assertion(keys.subject, TestKeys.SUBJECT_ISSUER, "alice", TestKeys.SUBJECT_AUDIENCE, Instant.now().minusSeconds(120), 60),
                TestKeys.assertion(keys.subject, TestKeys.SUBJECT_ISSUER, "alice", TestKeys.SUBJECT_AUDIENCE, Instant.now(), 600))) {
            var request = keys.exchange("alice", null, null); request.put("subject_token", encoded);
            assertEquals("invalid_grant", assertThrows(OAuthFailure.class, () -> tokens.exchange(request)).code());
        }
    }
    @Test void unapprovedSigningAlgorithmIsRejected() throws Exception {
        var request = keys.exchange("alice", null, null);
        var claims = SignedJWT.parse(request.get("subject_token")).getJWTClaimsSet();
        request.put("subject_token", TestKeys.sign(keys.subject, JWSAlgorithm.RS512, JOSEObjectType.JWT, claims));
        assertEquals("invalid_grant", assertThrows(OAuthFailure.class, () -> tokens.exchange(request)).code());
    }
    @Test void bothAssertionTypesRejectReplay() {
        var request = keys.exchange("alice", null, null); tokens.exchange(request);
        assertEquals("invalid_client", assertThrows(OAuthFailure.class, () -> tokens.exchange(request)).code());
        var next = keys.exchange("alice", null, null); next.put("subject_token", request.get("subject_token"));
        assertEquals("invalid_grant", assertThrows(OAuthFailure.class, () -> tokens.exchange(next)).code());
    }
    @Test void requestedScopesCannotElevateAndClientAllowlistRestricts() {
        var request = keys.exchange("alice", null, null); request.put("scope", "member:write");
        assertEquals("invalid_scope", assertThrows(OAuthFailure.class, () -> tokens.exchange(request)).code());
        var second = keys.exchange("alice", null, null); second.put("scope", "tenant:read");
        assertEquals("tenant:read", tokens.exchange(second).scope());
    }
    @Test void grantChangesAndPrincipalDeactivationApplyToExistingToken() {
        var token = tokens.exchange(keys.exchange("alice", null, null)).access_token();
        when(control.resolveGrant(principal, null, null)).thenReturn(Set.of("tenant:read"));
        assertEquals(Set.of("tenant:read"), tokens.authenticate(token).scopes());
        when(control.isPrincipalActive(principal)).thenReturn(false);
        assertThrows(PlatformException.class, () -> tokens.authenticate(token));
    }
    @Test void appSelectorRequiresTenantAndTargetMembership() {
        var request = keys.exchange("alice", null, UUID.randomUUID());
        assertEquals("invalid_target", assertThrows(OAuthFailure.class, () -> tokens.exchange(request)).code());
    }
    @Test void longSubjectRemainsStableWhileDisplayNameIsBounded() {
        String subject = "x".repeat(240);
        tokens.exchange(keys.exchange(subject, null, null));
        verify(control).ensurePrincipal(TestKeys.SUBJECT_ISSUER, subject, "x".repeat(160));
    }
    @Test void emojiSubjectKeepsIdentityWhileDisplayNameUsesUtf16Bound() {
        String subject = "😀".repeat(100);
        tokens.exchange(keys.exchange(subject, null, null));
        verify(control).ensurePrincipal(TestKeys.SUBJECT_ISSUER, subject, "😀".repeat(80));
    }
    @Test void subjectCannotReplayAcrossTwoAliasesForSameIssuer() {
        var p = keys.properties();
        var aliasClient = new AuthProperties.ServiceClient(keys.path("client-public.pem"), "dsh-alias", TestKeys.SCOPES);
        var alias = new AuthProperties(p.issuer(),p.audience(),p.tokenEndpointAudience(),p.subjectAudience(),p.signingPrivateKeyPath(),p.signingPublicKeyPath(),p.signingKeyId(),p.accessTokenTtlSeconds(),
                java.util.Map.of(TestKeys.CLIENT, p.clients().get(TestKeys.CLIENT), "second-client", aliasClient),
                java.util.Map.of("dsh", p.subjectIssuers().get("dsh"), "dsh-alias", p.subjectIssuers().get("dsh")));
        var aliasedTokens = new TokenService(alias, control);
        var first = keys.exchange("alice", null, null);
        aliasedTokens.exchange(first);
        var second = keys.exchange("alice", null, null);
        second.put("client_id", "second-client");
        second.put("client_assertion", TestKeys.assertion(keys.client,"second-client","second-client",TestKeys.TOKEN_ENDPOINT,Instant.now(),60));
        second.put("subject_token",first.get("subject_token"));
        assertEquals("invalid_grant", assertThrows(OAuthFailure.class, () -> aliasedTokens.exchange(second)).code());
    }
    @Test void databaseOutageIsNotReportedAsInvalidIdentity() {
        var token = tokens.exchange(keys.exchange("alice", null, null)).access_token();
        when(control.isPrincipalActive(principal)).thenThrow(new DataAccessResourceFailureException("sensitive database detail"));
        assertThrows(DataAccessResourceFailureException.class, () -> tokens.authenticate(token));
    }
    @Test void serviceTokenIsBoundToOneAppWithOnlyPublishCall() throws Exception {
        UUID tenant = UUID.randomUUID(), app = UUID.randomUUID();
        when(control.isAppActive(tenant, app)).thenReturn(true);
        var response = tokens.exchange(keys.service(tenant, app));
        assertEquals("publish:call", response.scope());
        var claims = SignedJWT.parse(response.access_token()).getJWTClaimsSet();
        assertEquals("service", claims.getStringClaim("token_use")); assertNull(claims.getClaim("act"));
        var actor = tokens.authenticate(response.access_token());
        assertNull(actor.principalId(), "a service token has no principal");
        assertEquals(TestKeys.CLIENT, actor.clientId());
        assertEquals(tenant, actor.tenantId()); assertEquals(app, actor.appId());
        assertEquals(Set.of("publish:call"), actor.scopes());
        verify(control, never()).ensurePrincipal(anyString(), anyString(), anyString());
        // Deactivating the app (or its tenant) stops existing service tokens immediately.
        when(control.isAppActive(tenant, app)).thenReturn(false);
        assertThrows(PlatformException.class, () -> tokens.authenticate(response.access_token()));
    }
    @Test void serviceTokenRequestsAreStrict() {
        UUID tenant = UUID.randomUUID(), app = UUID.randomUUID();
        when(control.isAppActive(tenant, app)).thenReturn(true);
        assertEquals("invalid_target", assertThrows(OAuthFailure.class, () -> tokens.exchange(keys.service(tenant, null))).code());
        var withSubject = keys.service(tenant, app); withSubject.put("subject_token", keys.exchange("alice", null, null).get("subject_token"));
        assertEquals("invalid_request", assertThrows(OAuthFailure.class, () -> tokens.exchange(withSubject)).code());
        var widened = keys.service(tenant, app); widened.put("scope", "publish:call data:write");
        assertEquals("invalid_scope", assertThrows(OAuthFailure.class, () -> tokens.exchange(widened)).code());
        var forged = keys.service(tenant, app);
        forged.put("client_assertion", TestKeys.assertion(keys.subject, TestKeys.CLIENT, TestKeys.CLIENT, TestKeys.TOKEN_ENDPOINT, Instant.now(), 60));
        assertEquals("invalid_client", assertThrows(OAuthFailure.class, () -> tokens.exchange(forged)).code());
        var replayed = keys.service(tenant, app); tokens.exchange(replayed);
        assertEquals("invalid_client", assertThrows(OAuthFailure.class, () -> tokens.exchange(replayed)).code());
        assertEquals("invalid_target", assertThrows(OAuthFailure.class, () -> tokens.exchange(keys.service(tenant, UUID.randomUUID()))).code(),
                "unknown or inactive app");
    }
    @Test void developersNeverGetPublishCallAndClientsMustAllowIt() {
        var developer = keys.exchange("alice", null, null); developer.put("scope", "publish:call");
        assertEquals("invalid_scope", assertThrows(OAuthFailure.class, () -> tokens.exchange(developer)).code());
        var p = keys.properties();
        var restricted = new AuthProperties(p.issuer(), p.audience(), p.tokenEndpointAudience(), p.subjectAudience(), p.signingPrivateKeyPath(),
                p.signingPublicKeyPath(), p.signingKeyId(), p.accessTokenTtlSeconds(),
                java.util.Map.of(TestKeys.CLIENT, new AuthProperties.ServiceClient(keys.path("client-public.pem"), "dsh", Set.of("tenant:read"))), p.subjectIssuers());
        UUID tenant = UUID.randomUUID(), app = UUID.randomUUID();
        when(control.isAppActive(tenant, app)).thenReturn(true);
        assertEquals("invalid_scope", assertThrows(OAuthFailure.class, () -> new TokenService(restricted, control).exchange(keys.service(tenant, app))).code());
    }
    @Test void missingSigningMaterialFailsStartup() {
        var p = keys.properties();
        var invalid = new AuthProperties(p.issuer(),p.audience(),p.tokenEndpointAudience(),p.subjectAudience(),null,p.signingPublicKeyPath(),p.signingKeyId(),p.accessTokenTtlSeconds(),p.clients(),p.subjectIssuers());
        assertThrows(IllegalStateException.class, () -> new TokenService(invalid, control));
    }
}
