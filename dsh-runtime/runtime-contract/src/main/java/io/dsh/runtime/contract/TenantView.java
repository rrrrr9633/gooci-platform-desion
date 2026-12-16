package io.dsh.runtime.contract;

import java.time.Instant;
import java.util.UUID;

public record TenantView(UUID id, String code, String name, TenantRole role, boolean active, Instant createdAt) {}
