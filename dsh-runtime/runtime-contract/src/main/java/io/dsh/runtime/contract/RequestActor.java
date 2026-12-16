package io.dsh.runtime.contract;

import java.util.Set;
import java.util.UUID;

/**
 * Verified identity and token constraints, never constructed from HTTP body fields. {@code verified} holds what
 * authentication read from the control plane for the token's own tenant and application during this request; it
 * spares the same request repeating those reads and never outlives the request.
 */
public record RequestActor(UUID principalId, String clientId, UUID tenantId, UUID appId, Set<String> scopes, Verified verified) {
    public RequestActor { scopes = Set.copyOf(scopes); }

    public RequestActor(UUID principalId, String clientId, UUID tenantId, UUID appId, Set<String> scopes) {
        this(principalId, clientId, tenantId, appId, scopes, null);
    }

    /**
     * Read while authenticating this request: the active principal's role in {@code tenantId} and in {@code appId}
     * (each null when the token has no such boundary). For a service token: its application was active.
     */
    public record Verified(TenantRole tenantRole, AppRole appRole) {}

    public void requireScope(String scope) {
        if (!scopes.contains(scope)) throw new PlatformException(ErrorCode.FORBIDDEN, "Required scope: " + scope);
    }
}
