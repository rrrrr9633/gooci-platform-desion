package io.dsh.runtime.persistence;

import io.dsh.runtime.contract.DataModel.*;
import java.util.*;

/**
 * Host-created capability fixed for one tenant, application and environment: the application schema, the application's
 * runtime role and the active entities. There is no end-user principal.
 * <p>
 * {@code credentials} are those of the target database's shared runtime login role (one per database, never per
 * application). It owns no table and can only switch: every transaction runs {@code SET LOCAL ROLE role}, so PostgreSQL
 * still enforces this application's schema usage and column grants. The capability lives only in the trusted runtime
 * process; Workers never receive it.
 */
public record DataAccess(UUID bindingId, UUID tenantId, UUID appId, Environment environment,
                         String schema, String role, PgCredentials credentials, Map<String, Resource> resources, boolean writable) {
    public DataAccess {
        Objects.requireNonNull(bindingId); Objects.requireNonNull(tenantId); Objects.requireNonNull(appId);
        Objects.requireNonNull(environment); Objects.requireNonNull(credentials);
        DataRules.physical(schema);
        if (role == null || !role.matches(DataRules.RUNTIME_ROLE)) throw DataRules.invalid("Application runtime role required");
        if (!credentials.username().matches(DataRules.EXECUTOR_ROLE)) throw DataRules.invalid("Shared runtime login role required");
        resources = Map.copyOf(resources);
    }

    /** One entity; {@code table} is its table in the application schema (the entity name). */
    public record Resource(UUID id, String table, Definition definition) {
        public Resource {
            Objects.requireNonNull(id);
            DataRules.physical(table);
            definition = DataRules.stored(definition);
        }

        /** System columns present and readable for every entity. */
        public List<String> systemFields() { return DataRules.SYSTEM_COLUMNS; }
    }
    @Override public String toString() { return "DataAccess[bindingId=" + bindingId + ", credentials=redacted]"; }
}
