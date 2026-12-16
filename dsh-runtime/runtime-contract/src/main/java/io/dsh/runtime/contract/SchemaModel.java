package io.dsh.runtime.contract;

import io.dsh.runtime.contract.DataModel.Definition;
import io.dsh.runtime.contract.DataModel.Field;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Table structure migration contracts. The runtime is the single authority for these rules. */
public final class SchemaModel {
    private SchemaModel() {}

    public enum Category { SAFE, DATA_CHECK, APPROVAL }

    /**
     * Complete desired state of an application's entities. Entities and fields absent from the list are
     * deprecated (kept, hidden); {@code purge} physically drops items deprecated in an earlier version.
     */
    public record PlanRequest(List<Definition> entities, List<String> purge) {}

    /** One migration step; {@code violations} is the number of existing rows that block it (data checks). */
    public record Step(Category category, String action, String entity, String field, String detail, Long violations) {}

    public record Plan(UUID id, String environment, int baseVersion, String status, boolean requiresApproval, boolean blocked,
                       List<Step> steps, Instant createdAt, Instant expiresAt) {}

    public record ApplyRequest(UUID planId, Boolean confirmDestructive) {}
    public record Applied(UUID planId, int version, int steps) {}

    /** Deprecated items keep their data until purged. {@code since} is the schema version that deprecated them. */
    public record DeprecatedField(String entity, Field field, int since) {}
    public record DeprecatedEntity(Definition definition, int since) {}
    /** {@code schema}: the application schema of this environment; table names equal entity names. */
    public record SchemaView(String environment, String schema, int version, List<Definition> entities, List<DeprecatedEntity> deprecatedEntities,
                             List<DeprecatedField> deprecatedFields) {}
}
