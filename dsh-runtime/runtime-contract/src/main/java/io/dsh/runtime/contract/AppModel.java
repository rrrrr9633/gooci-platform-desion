package io.dsh.runtime.contract;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Application manifest, revisions and function invocation contracts. The platform has no end-user identities. */
public final class AppModel {
    private AppModel() {}

    /**
     * {@code app.json}. {@code code} equals the application's registered code. Pages may call only the declared
     * functions and query only entities with {@code pageRead}.
     */
    public record Manifest(String code, String name, List<Page> pages, Map<String, FunctionPolicy> functions, Map<String, EntityPolicy> entities) {}
    public record Page(String path, String title) {}
    public record FunctionPolicy(String description) {}
    public record EntityPolicy(Boolean pageRead) {}

    /** Complete workspace snapshot of one application. Sources are single-file synchronous ESM modules. */
    public record RevisionRequest(Manifest manifest, Map<String, String> functions) {}
    public record FunctionView(String name, String sha256, int bytes) {}
    public record RevisionView(UUID id, UUID appId, String environment, String digest, Manifest manifest,
                               List<FunctionView> functions, UUID createdBy, Instant createdAt, boolean reused) {}

    /** Trusted host view of one function inside an immutable revision. */
    public record ExecutableFunction(UUID revisionId, Manifest manifest, String name, String sha256, String source) {}

    /** {@code seed}: rows per entity inserted before the function in the same transaction; dry runs only. */
    public record RunRequest(Object input, Boolean dryRun, Map<String, List<Map<String, Object>>> seed) {}

    /** A publish-link call of a prod function: always committed, never a dry run. */
    public record CallRequest(Object input) {}

    /**
     * One published page file below {@code pages/}. The DSH plugin keeps the bytes under the release's page digest;
     * the runtime records the list, its limits and its digest.
     */
    public record PageFile(String path, String sha256, Long bytes) {}
    /** Publish the current dev revision with these page files; prod tables follow the current dev definitions. */
    public record PublishRequest(UUID revisionId, List<PageFile> pages) {}
    /** Make the content of an earlier release current again; tables do not roll back. */
    public record RollbackRequest(UUID releaseId) {}
    /** Applying a publish plan always requires the developer's explicit confirmation. */
    public record PublishApply(UUID planId, Boolean confirm) {}

    public record Changes(List<String> added, List<String> changed, List<String> removed) {}
    /** Prod migration of a publish plan, computed against prod's current tables and data. */
    public record SchemaChanges(int baseVersion, List<SchemaModel.Step> steps, boolean blocked) {}
    /**
     * Immutable publish or rollback plan. {@code unchanged} plans cannot be applied; {@code warnings} explain what
     * the change means for running pages and for later rollbacks.
     */
    public record PublishPlanView(UUID id, String kind, String status, UUID revisionId, String pagesDigest, UUID baseReleaseId,
                                  Integer baseReleaseNumber, UUID rollbackOf, Integer rollbackOfNumber, Changes functions, Changes pages,
                                  SchemaChanges schema, List<String> warnings, boolean blocked, boolean unchanged,
                                  Instant createdAt, Instant expiresAt, UUID releaseId) {}
    /** A numbered prod release. {@code schemaVersion} is the prod table structure after it was applied. */
    public record ReleaseView(UUID id, int number, String kind, UUID revisionId, Manifest manifest, String pagesDigest, int pageCount,
                              int schemaVersion, UUID rollbackOf, Integer rollbackOfNumber, boolean current, UUID createdBy, Instant createdAt) {}
}
