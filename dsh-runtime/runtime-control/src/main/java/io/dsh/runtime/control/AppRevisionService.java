package io.dsh.runtime.control;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.dsh.runtime.contract.AppModel.*;
import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.contract.RequestActor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Immutable application revisions and environment pointers. Sources are stored content-addressed per tenant and
 * re-hashed when loaded for execution. Only registered revisions can be executed; no endpoint accepts source to run.
 */
public final class AppRevisionService {
    public static final int MAXIMUM_BODY = 5 * 1024 * 1024;
    /** Strict parser: unknown or mistyped fields in app.json are reported, not ignored. */
    private static final ObjectMapper STRICT = JsonMapper.builder(JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(MAXIMUM_BODY).build())
                    .build())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    /** Sources larger than this are re-read for each run instead of being kept in memory. */
    private static final int CACHED_SOURCE_BYTES = 64 * 1024;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ControlService control;
    private final SourceValidationService validations;
    private final String prefix;
    // Revisions never change once stored, so their manifests and verified sources are cached by ID. Environment
    // pointers move and are always read from the database.
    private final Map<UUID, Manifest> manifests = lru(256);
    private final Map<FunctionKey, ExecutableFunction> functions = lru(512);
    private record FunctionKey(UUID tenant, UUID revision, String name) {}

    /** Discard cached source bytes and manifests after their owning application is physically deleted. */
    public void forgetRevisions(List<UUID> revisions) {
        synchronized (manifests) { manifests.keySet().removeAll(revisions); }
        synchronized (functions) { functions.keySet().removeIf(key -> revisions.contains(key.revision())); }
    }

    public AppRevisionService(DataSource dataSource, String schema, ControlService control, SourceValidationService validations) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.tx.setTimeout(20);
        this.control = control;
        this.validations = Objects.requireNonNull(validations);
        this.prefix = '"' + ControlProperties.validateSchema(schema) + "\".";
    }

    /** Parse a revision upload strictly, reporting the JSON path of unknown or mistyped fields. */
    public static RevisionRequest parse(String body) {
        if (body == null || body.isBlank()) throw ManifestRules.invalid("请求体为空", "body");
        try { return STRICT.readValue(body, RevisionRequest.class); }
        catch (UnrecognizedPropertyException e) {
            throw ManifestRules.invalid("不支持的字段 " + path(e), path(e));
        } catch (MismatchedInputException e) {
            throw ManifestRules.invalid("字段 " + path(e) + " 的类型不正确", path(e));
        } catch (Exception e) {
            throw ManifestRules.invalid("请求体不是有效的 JSON", "body");
        }
    }

    /** Register the workspace snapshot as the dev revision. Identical content reuses the existing revision. */
    public RevisionView saveDev(RequestActor actor, UUID tenant, UUID app, RevisionRequest request) {
        control.authorizeAppAction(actor, tenant, app, "action:execute");
        if (request == null) throw ManifestRules.invalid("请求体为空", "body");
        var manifest = ManifestRules.manifest(request.manifest());
        var sources = ManifestRules.sources(manifest, request.functions());
        var hashes = new TreeMap<String, String>();
        sources.forEach((name, source) -> hashes.put(name, sha256(source.getBytes(StandardCharsets.UTF_8))));
        // No application row lock, transaction or business connection is held during source inspection.
        sources.forEach((name, source) -> validations.ensure(tenant, name, hashes.get(name), source));
        String manifestJson = json(manifest);
        String digest = sha256((manifestJson + "\n" + hashes.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("\n"))).getBytes(StandardCharsets.UTF_8));
        return tx.execute(status -> {
            String code = lockApp(tenant, app);
            if (!code.equals(manifest.code())) throw ManifestRules.invalid("app.json 的 code 必须与应用登记的编码 " + code + " 一致", "manifest.code");
            control.authorizeAppAction(actor, tenant, app, "action:execute");
            var existing = jdbc.query("SELECT id FROM " + table("app_revisions") + " WHERE app_id = ? AND digest = ?",
                    (rs, n) -> rs.getObject(1, UUID.class), app, digest);
            boolean reused = !existing.isEmpty();
            UUID revision = reused ? existing.getFirst() : UUID.randomUUID();
            if (!reused) {
                for (var entry : sources.entrySet()) {
                    byte[] bytes = entry.getValue().getBytes(StandardCharsets.UTF_8);
                    jdbc.update("INSERT INTO " + table("app_blobs") + " (tenant_id, sha256, size_bytes, content) VALUES (?, ?, ?, ?)"
                            + " ON CONFLICT (tenant_id, sha256) DO NOTHING", tenant, hashes.get(entry.getKey()), bytes.length, bytes);
                }
                jdbc.update("INSERT INTO " + table("app_revisions") + " (id, tenant_id, app_id, digest, manifest, created_by)"
                        + " VALUES (?, ?, ?, ?, ?::jsonb, ?)", revision, tenant, app, digest, manifestJson, actor.principalId());
                for (var entry : hashes.entrySet())
                    jdbc.update("INSERT INTO " + table("app_revision_functions") + " (revision_id, tenant_id, name, sha256) VALUES (?, ?, ?, ?)",
                            revision, tenant, entry.getKey(), entry.getValue());
            }
            jdbc.update("INSERT INTO " + table("app_environments") + " (tenant_id, app_id, environment, revision_id, updated_by)"
                    + " VALUES (?, ?, 'dev', ?, ?) ON CONFLICT (app_id, environment) DO UPDATE"
                    + " SET revision_id = EXCLUDED.revision_id, updated_by = EXCLUDED.updated_by, updated_at = now()",
                    tenant, app, revision, actor.principalId());
            return view(tenant, app, "dev", revision, reused);
        });
    }

    public RevisionView current(RequestActor actor, UUID tenant, UUID app, String environment) {
        control.authorizeAppAction(actor, tenant, app, "app:read");
        UUID revision = pointer(tenant, app, environment);
        if (revision == null) throw new PlatformException(ErrorCode.NOT_FOUND, "该环境还没有应用修订",
                Map.of("rule", "no_revision", "hint", "先提交 app.json 与函数源码生成 dev 修订"));
        return view(tenant, app, environment, revision, false);
    }

    /** Current manifest of an environment, or empty before the first revision. */
    public Optional<Manifest> currentManifest(RequestActor actor, UUID tenant, UUID app, String environment) {
        control.authorizeAppAction(actor, tenant, app, "app:read");
        UUID revision = pointer(tenant, app, environment);
        return revision == null ? Optional.empty() : Optional.of(manifest(revision));
    }

    /** Load a function of the environment's current revision for execution; the stored hash is verified. */
    public ExecutableFunction executable(RequestActor actor, UUID tenant, UUID app, String environment, String function) {
        control.authorizeAppAction(actor, tenant, app, "action:execute");
        UUID revision = pointer(tenant, app, environment);
        if (revision == null) throw new PlatformException(ErrorCode.NOT_FOUND, "该环境还没有应用修订",
                Map.of("rule", "no_revision", "hint", "先提交 app.json 与函数源码生成 dev 修订"));
        return load(tenant, revision, function);
    }

    /** A function of the published (prod) revision, for the DSH service calling on behalf of a publish link. */
    public ExecutableFunction executablePublished(RequestActor actor, UUID tenant, UUID app, String function) {
        control.authorizePublishCall(actor, tenant, app);
        UUID revision = pointer(tenant, app, "prod");
        if (revision == null) throw new PlatformException(ErrorCode.NOT_FOUND, "应用尚未发布", Map.of("rule", "not_published"));
        return load(tenant, revision, function);
    }

    /** Manifest of the published revision, for page queries through a publish link. */
    public Manifest publishedManifest(RequestActor actor, UUID tenant, UUID app) {
        control.authorizePublishCall(actor, tenant, app);
        UUID revision = pointer(tenant, app, "prod");
        if (revision == null) throw new PlatformException(ErrorCode.NOT_FOUND, "应用尚未发布", Map.of("rule", "not_published"));
        return manifest(revision);
    }

    /** Trusted: the caller has authorized. Current revision of an environment, or null. */
    public UUID currentRevisionId(UUID tenant, UUID app, String environment) { return pointer(tenant, app, environment); }

    /** Trusted: the caller has authorized. Manifest and function hashes of one revision of the application. */
    public RevisionContent content(UUID tenant, UUID app, UUID revision) {
        var manifests = jdbc.query("SELECT manifest::text FROM " + table("app_revisions") + " WHERE id = ? AND tenant_id = ? AND app_id = ?",
                (rs, n) -> rs.getString(1), revision, tenant, app);
        if (manifests.isEmpty()) throw new PlatformException(ErrorCode.NOT_FOUND, "修订不存在", Map.of("rule", "unknown_revision"));
        var functions = new TreeMap<String, String>();
        jdbc.query("SELECT name, sha256 FROM " + table("app_revision_functions") + " WHERE revision_id = ?",
                rs -> { functions.put(rs.getString(1), rs.getString(2)); }, revision);
        return new RevisionContent(revision, readManifest(manifests.getFirst()), Collections.unmodifiableSortedMap(functions));
    }
    public record RevisionContent(UUID id, Manifest manifest, SortedMap<String, String> functions) {}

    private ExecutableFunction load(UUID tenant, UUID revision, String function) {
        if (!ManifestRules.functionName(function)) throw new PlatformException(ErrorCode.NOT_FOUND, "函数不存在", Map.of("rule", "unknown_function"));
        var key = new FunctionKey(tenant, revision, function);
        var cached = functions.get(key);
        if (cached != null) return cached;
        var rows = jdbc.query("SELECT f.sha256, b.content FROM " + table("app_revision_functions") + " f JOIN " + table("app_blobs")
                + " b ON b.tenant_id = f.tenant_id AND b.sha256 = f.sha256 WHERE f.revision_id = ? AND f.tenant_id = ? AND f.name = ?",
                (rs, n) -> Map.entry(rs.getString(1), rs.getBytes(2)), revision, tenant, function);
        if (rows.isEmpty()) throw new PlatformException(ErrorCode.NOT_FOUND, "当前修订中没有函数 " + function,
                Map.of("rule", "unknown_function", "hint", "在 app.json 的 functions 中声明并提交 functions/" + function + ".mjs"));
        String sha = rows.getFirst().getKey();
        byte[] content = rows.getFirst().getValue();
        if (!sha256(content).equals(sha)) throw new PlatformException(ErrorCode.INTERNAL_ERROR, "Stored function failed integrity check");
        String source = new String(content, StandardCharsets.UTF_8);
        // Existing revisions and new rule versions are checked once before they can execute, then persisted.
        validations.ensure(tenant, function, sha, source);
        var loaded = new ExecutableFunction(revision, manifest(revision), function, sha, source);
        if (content.length <= CACHED_SOURCE_BYTES) functions.put(key, loaded);
        return loaded;
    }

    private RevisionView view(UUID tenant, UUID app, String environment, UUID revision, boolean reused) {
        var functions = jdbc.query("SELECT f.name, f.sha256, b.size_bytes FROM " + table("app_revision_functions") + " f JOIN "
                + table("app_blobs") + " b ON b.tenant_id = f.tenant_id AND b.sha256 = f.sha256 WHERE f.revision_id = ? ORDER BY f.name",
                (rs, n) -> new FunctionView(rs.getString(1), rs.getString(2), rs.getInt(3)), revision);
        return jdbc.queryForObject("SELECT id, app_id, digest, manifest::text, created_by, created_at FROM " + table("app_revisions")
                + " WHERE id = ? AND tenant_id = ? AND app_id = ?", (rs, n) -> revisionView(rs, environment, functions, reused), revision, tenant, app);
    }

    private RevisionView revisionView(ResultSet rs, String environment, List<FunctionView> functions, boolean reused) throws SQLException {
        return new RevisionView(rs.getObject("id", UUID.class), rs.getObject("app_id", UUID.class), environment, rs.getString("digest"),
                readManifest(rs.getString("manifest")), functions, rs.getObject("created_by", UUID.class),
                rs.getTimestamp("created_at").toInstant(), reused);
    }

    private UUID pointer(UUID tenant, UUID app, String environment) {
        if (!"dev".equals(environment) && !"prod".equals(environment)) throw ManifestRules.invalid("环境只能是 dev 或 prod", "environment");
        var rows = jdbc.query("SELECT revision_id FROM " + table("app_environments") + " WHERE tenant_id = ? AND app_id = ? AND environment = ?",
                (rs, n) -> rs.getObject(1, UUID.class), tenant, app, environment);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Manifest manifest(UUID revision) {
        var cached = manifests.get(revision);
        if (cached != null) return cached;
        var manifest = readManifest(jdbc.queryForObject("SELECT manifest::text FROM " + table("app_revisions") + " WHERE id = ?", String.class, revision));
        manifests.put(revision, manifest);
        return manifest;
    }

    private static <K, V> Map<K, V> lru(int capacity) {
        return Collections.synchronizedMap(new LinkedHashMap<K, V>(16, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<K, V> eldest) { return size() > capacity; }
        });
    }

    /** Lock the application row; returns its immutable code. */
    private String lockApp(UUID tenant, UUID app) {
        var codes = jdbc.query("SELECT code FROM " + table("apps") + " WHERE id = ? AND tenant_id = ? AND active FOR UPDATE",
                (rs, n) -> rs.getString(1), app, tenant);
        if (codes.isEmpty()) throw new PlatformException(ErrorCode.NOT_FOUND, "App not found in tenant");
        return codes.getFirst();
    }

    private static Manifest readManifest(String json) {
        try { return STRICT.readValue(json, Manifest.class); }
        catch (Exception e) { throw new PlatformException(ErrorCode.INTERNAL_ERROR, "Stored manifest is invalid"); }
    }
    private static String json(Object value) {
        try { return STRICT.writeValueAsString(value); }
        catch (Exception e) { throw new PlatformException(ErrorCode.INTERNAL_ERROR, "Manifest serialization failed"); }
    }
    private static String path(JsonMappingException e) {
        String path = e.getPath().stream().map(r -> r.getFieldName() != null ? r.getFieldName() : "[" + r.getIndex() + "]")
                .map(s -> s.matches("[A-Za-z0-9_.\\[\\]-]{1,64}") ? s : "?").collect(Collectors.joining("."));
        return path.isEmpty() ? "body" : path.replace(".[", "[");
    }
    static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private String table(String name) { return prefix + name; }
}
