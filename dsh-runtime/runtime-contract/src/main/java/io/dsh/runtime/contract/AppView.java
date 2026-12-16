package io.dsh.runtime.contract;

import java.time.Instant;
import java.util.UUID;

public record AppView(UUID id, UUID tenantId, String code, String name, AppRole role, boolean active, Instant createdAt) {}
