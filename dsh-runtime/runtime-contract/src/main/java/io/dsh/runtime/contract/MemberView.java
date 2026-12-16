package io.dsh.runtime.contract;

import java.util.UUID;

public record MemberView(UUID principalId, String displayName, TenantRole role, boolean active) {}
