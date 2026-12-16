package io.dsh.runtime.engine;

import java.util.Objects;

/** Trusted launch binding, never constructed from guest input. */
public record ExecutionIdentity(String tenantId, String appId, String environment, String executionId) {
    public ExecutionIdentity {
        for (String value : new String[]{tenantId, appId, environment, executionId}) {
            Objects.requireNonNull(value, "identity field");
            if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
                throw new IllegalArgumentException("Invalid identity field");
            }
        }
    }
}
