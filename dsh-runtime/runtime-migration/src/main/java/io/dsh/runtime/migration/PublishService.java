package io.dsh.runtime.migration;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.AppModel.*;
import io.dsh.runtime.contract.DataModel.Environment;
import io.dsh.runtime.contract.SchemaModel.Category;
import io.dsh.runtime.contract.SchemaModel.Step;
import io.dsh.runtime.control.AppRevisionService;
import io.dsh.runtime.control.ControlService;
import io.dsh.runtime.persistence.DataJson;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static io.dsh.runtime.persistence.DataRules.detail;

/**
 * Publishing: promote the current dev revision (with the page file list kept by the DSH plugin) to a numbered prod
 * release, migrating prod tables towards the current dev definitions, or roll back to an earlier release's content.
 * Plans are immutable and record what they were computed against; applying one requires explicit confirmation and
 * fails when prod has moved since. Prod DDL runs in one target transaction; the catalog, the release and the prod
 * pointer change in one control-database transaction.
 */
public final class PublishService {
    public static final int MAX_PAGES = 256;
    public static final long MAX_PAGE_BYTES = 32L * 1024 * 1024, MAX_TOTAL_BYTES = 64L * 1024 * 1024;
    private static final Duration PLAN_TTL = Duration.ofMinutes(30);
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");
    /** Same page file types as the DSH plugin serves. */
    private static final Set<String> TYPES = Set.of(".html", ".css", ".js", ".mjs", ".json", ".svg", ".png", ".jpg", ".jpeg", ".webp", ".gif",
            ".ico", ".woff", ".woff2", ".ttf", ".txt", ".md");

    private final DataResourceService data;
    private final SchemaService schemas;
    private final AppRevisionService revisions;
    private final ControlService control;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public PublishService(DataSource controlDb, DataResourceService data, SchemaService schemas, AppRevisionService revisions, ControlService control) {
        this.data = data; this.schemas = schemas; this.revisions = revisions; this.control = control;
        this.jdbc = new JdbcTemplate(controlDb);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(controlDb));
        this.tx.setTimeout(120);
    }

    public static PublishRequest parsePublish(String body) { return SchemaService.strict(body, PublishRequest.class); }
    public static RollbackRequest parseRollback(String body) { return SchemaService.strict(body, RollbackRequest.class); }
    public static PublishApply parseApply(String body) { return SchemaService.strict(body, PublishApply.class); }

    /** Stored with the plan; everything the approval shows and the apply checks. */
    record Summary(Changes functions, Changes pages, SchemaChanges schema, List<String> warnings, boolean unchanged,
                   UUID rollbackOf, Integer rollbackOfNumber, Integer baseReleaseNumber) {}

    /** Plan publishing the current dev revision: prod migration (checked against prod data) and content changes. */
    public PublishPlanView planPublish(RequestActor actor, UUID tenant, UUID app, PublishRequest request) {
        control.authorizePublish(actor, tenant, app);
        if (request == null || request.revisionId() == null) throw invalid("需要 revisionId（当前 dev 修订）", "revisionId");
        var pages = pages(request.pages());
        if (!request.revisionId().equals(revisions.currentRevisionId(tenant, app, "dev")))
            throw conflict("只能发布当前 dev 修订；dev 修订已变化，请重新同步后再生成发布计划", "revision_stale");
        var content = revisions.content(tenant, app, request.revisionId());
        requireDeclaredPages(content.manifest(), pages);
        var current = currentRow(tenant, app);
        var prod = schemas.planProd(actor, tenant, app, UUID.randomUUID(), current == null ? 0 : current.devSchemaVersion());
        var steps = prod.plan().steps();
        var before = current == null ? Map.<String, String>of() : revisions.content(tenant, app, current.revisionId()).functions();
        String digest = digest(pages);
        boolean unchanged = current != null && current.revisionId().equals(request.revisionId()) && current.pagesDigest().equals(digest) && steps.isEmpty();
        var warnings = new ArrayList<String>();
        if (current == null) warnings.add("首次发布：prod 数据与 dev 分开且初始为空。持有链接的人都能调用 app.json 声明的函数、查询开放 pageRead 的实体；需要保护的操作请在函数中校验。");
        if (prod.plan().blocked()) warnings.add("prod 现有数据不满足部分迁移步骤（见 violations）：先在 dev 把字段改为可空或去掉唯一约束并发布，用函数补齐 prod 数据后再收紧。");
        if (steps.stream().anyMatch(s -> s.category() == Category.APPROVAL))
            warnings.add("包含重命名或废弃：切换前仍在执行的旧版本调用可能失败；以后回滚到更早的发布也不会恢复表结构。");
        var summary = new Summary(changes(before, content.functions()), changes(current == null ? Map.of() : hashes(current.pages()), hashes(pages)),
                new AppModel.SchemaChanges(prod.plan().baseVersion(), steps, prod.plan().blocked()), List.copyOf(warnings), unchanged, null, null,
                current == null ? null : current.number());
        return insert(actor, tenant, app, "PUBLISH", request.revisionId(), pages, digest, current, prod.plan().baseVersion(), prod.devVersion(),
                prod.plan().id(), summary, prod.plan().blocked());
    }

    /** Plan making an earlier release's functions and pages current again. Tables keep their current structure. */
    public PublishPlanView planRollback(RequestActor actor, UUID tenant, UUID app, RollbackRequest request) {
        control.authorizePublish(actor, tenant, app);
        if (request == null || request.releaseId() == null) throw invalid("需要 releaseId（要回滚到的发布）", "releaseId");
        var current = currentRow(tenant, app);
        if (current == null) throw conflict("应用尚未发布", "not_published");
        var target = row(tenant, app, request.releaseId());
        var binding = data.bindingFor(tenant, app, Environment.prod);
        boolean unchanged = target.revisionId().equals(current.revisionId()) && target.pagesDigest().equals(current.pagesDigest());
        var warnings = new ArrayList<String>();
        var since = jdbc.query("SELECT p.steps::text FROM " + table("schema_versions") + " v JOIN " + table("schema_plans")
                + " p ON p.id = v.plan_id WHERE v.binding_id = ? AND v.version > ? ORDER BY v.version",
                (r, n) -> List.of(DataJson.read(r.getString(1), Step[].class)), binding.id(), target.schemaVersion());
        var risky = since.stream().flatMap(List::stream).filter(s -> s.category() != Category.SAFE)
                .map(s -> s.action() + " " + s.entity() + (s.field() == null ? "" : "." + s.field())).distinct().toList();
        if (!risky.isEmpty()) warnings.add("第 " + target.number() + " 版发布之后表结构有不兼容的变化（" + String.join("；", risky.subList(0, Math.min(12, risky.size())))
                + (risky.size() > 12 ? " 等" : "") + "）。表结构不回退：旧版本函数若引用已改名、废弃或删除的字段会失败。");
        var summary = new Summary(changes(revisions.content(tenant, app, current.revisionId()).functions(), revisions.content(tenant, app, target.revisionId()).functions()),
                changes(hashes(current.pages()), hashes(target.pages())), null, List.copyOf(warnings), unchanged, target.id(), target.number(), current.number());
        return insert(actor, tenant, app, "ROLLBACK", target.revisionId(), target.pages(), target.pagesDigest(), current, binding.schemaVersion(),
                current.devSchemaVersion(), null, summary, false);
    }

    public PublishPlanView plan(RequestActor actor, UUID tenant, UUID app, UUID planId) {
        control.authorizeAppAction(actor, tenant, app, "app:read");
        return planRow(tenant, app, planId, false).view();
    }

    /** Apply a confirmed plan: prod migration, then a new release and the prod pointer, all or nothing. */
    public ReleaseView apply(RequestActor actor, UUID tenant, UUID app, PublishApply request) {
        control.authorizePublish(actor, tenant, app);
        if (request == null || request.planId() == null) throw invalid("需要 planId", "planId");
        if (!Boolean.TRUE.equals(request.confirm())) throw conflict("发布需要确认：在 DSH 中审批后带 confirm: true 再执行", "approval_required");
        UUID releaseId = tx.execute(status -> {
            data.lock(tenant);
            control.authorizePublish(actor, tenant, app);
            if (jdbc.query("SELECT id FROM " + table("apps") + " WHERE id = ? AND tenant_id = ? AND active FOR UPDATE", (r, n) -> 1, app, tenant).isEmpty())
                throw new PlatformException(ErrorCode.NOT_FOUND, "App not found in tenant");
            var plan = planRow(tenant, app, request.planId(), true);
            if (plan.status().equals("APPLIED")) return plan.releaseId();
            if (Instant.now().isAfter(plan.expiresAt())) throw conflict("计划已过期，请重新生成", "plan_expired");
            if (plan.blocked()) throw conflict("prod 数据检查未通过，不能发布；按计划中的提示调整后重新生成", "plan_blocked");
            if (plan.summary().unchanged()) throw conflict("与当前发布相同，没有需要发布的变化", "nothing_to_publish");
            var current = currentRow(tenant, app);
            if (!Objects.equals(current == null ? null : current.id(), plan.baseReleaseId()))
                throw conflict("生成计划后 prod 已有新的发布，请重新生成计划", "plan_stale");
            int schemaVersion;
            if (plan.kind().equals("PUBLISH")) schemaVersion = schemas.applyPublished(actor, tenant, app, plan.schemaPlanId()).version();
            else {
                var binding = data.reload(data.bindingFor(tenant, app, Environment.prod));
                if (binding.schemaVersion() != plan.baseSchemaVersion()) throw conflict("生成计划后 prod 表结构已变化，请重新生成计划", "plan_stale");
                schemaVersion = binding.schemaVersion();
            }
            Integer last = jdbc.queryForObject("SELECT max(number) FROM " + table("app_releases") + " WHERE app_id = ?", Integer.class, app);
            UUID id = UUID.randomUUID();
            jdbc.update("INSERT INTO " + table("app_releases") + " (id, tenant_id, app_id, number, kind, revision_id, pages, pages_digest, schema_version,"
                            + " dev_schema_version, plan_id, rollback_of, created_by) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)",
                    id, tenant, app, last == null ? 1 : last + 1, plan.kind(), plan.revisionId(), DataJson.write(plan.pages()), plan.pagesDigest(),
                    schemaVersion, plan.devSchemaVersion(), plan.id(), plan.summary().rollbackOf(), actor.principalId());
            jdbc.update("INSERT INTO " + table("app_environments") + " (tenant_id, app_id, environment, revision_id, release_id, updated_by)"
                    + " VALUES (?, ?, 'prod', ?, ?, ?) ON CONFLICT (app_id, environment) DO UPDATE SET revision_id = EXCLUDED.revision_id,"
                    + " release_id = EXCLUDED.release_id, updated_by = EXCLUDED.updated_by, updated_at = now()", tenant, app, plan.revisionId(), id, actor.principalId());
            jdbc.update("UPDATE " + table("publish_plans") + " SET status = 'APPLIED', release_id = ?, applied_at = now() WHERE id = ?", id, plan.id());
            return id;
        });
        return view(tenant, app, row(tenant, app, releaseId));
    }

    /** Release history, newest first. */
    public List<ReleaseView> releases(RequestActor actor, UUID tenant, UUID app) {
        control.authorizeAppAction(actor, tenant, app, "app:read");
        return jdbc.query(releaseSql() + " WHERE r.tenant_id = ? AND r.app_id = ? ORDER BY r.number DESC LIMIT 100", this::releaseRow, tenant, app)
                .stream().map(r -> view(tenant, app, r)).toList();
    }

    public ReleaseView current(RequestActor actor, UUID tenant, UUID app) {
        control.authorizeAppAction(actor, tenant, app, "app:read");
        var current = currentRow(tenant, app);
        if (current == null) throw new PlatformException(ErrorCode.NOT_FOUND, "应用尚未发布", detail("rule", "not_published"));
        return view(tenant, app, current);
    }

    // ---- page file list -----------------------------------------------------------------------------------

    /** Validated page file list, sorted by path. */
    static List<PageFile> pages(List<PageFile> pages) {
        if (pages == null || pages.isEmpty()) throw invalid("至少需要一个页面文件", "pages");
        if (pages.size() > MAX_PAGES) throw invalid("页面最多 " + MAX_PAGES + " 个文件", "pages");
        var byPath = new TreeMap<String, PageFile>();
        long total = 0;
        for (int i = 0; i < pages.size(); i++) {
            var page = pages.get(i);
            String at = "pages[" + i + "]";
            if (page == null || !pagePath(page.path()))
                throw invalid("页面路径需为 pages/ 下的相对路径（每段为字母、数字或 _.-，不以 . 开头），类型受支持，且不在 _sdk/、__gooci/ 下", at + ".path");
            if (page.sha256() == null || !SHA.matcher(page.sha256()).matches()) throw invalid("sha256 需为 64 位小写十六进制", at + ".sha256");
            if (page.bytes() == null || page.bytes() < 0 || page.bytes() > MAX_PAGE_BYTES) throw invalid("单个页面文件不能超过 32 MiB", at + ".bytes");
            if (byPath.put(page.path(), page) != null) throw invalid("页面路径重复：" + page.path(), at + ".path");
            total += page.bytes();
        }
        if (total > MAX_TOTAL_BYTES) throw invalid("页面文件总计不能超过 64 MiB", "pages");
        if (byPath.keySet().stream().noneMatch(p -> p.endsWith(".html"))) throw invalid("至少需要一个 .html 页面", "pages");
        return List.copyOf(byPath.values());
    }

    static boolean pagePath(String path) {
        if (path == null || path.isEmpty() || path.length() > 240 || path.startsWith("_sdk/") || path.startsWith("__gooci/")) return false;
        var parts = path.split("/", -1);
        if (parts.length > 13) return false;
        for (var part : parts) if (!SEGMENT.matcher(part).matches()) return false;
        int dot = path.lastIndexOf('.');
        return dot > path.lastIndexOf('/') && TYPES.contains(path.substring(dot));
    }

    /** SHA-256 over {@code path TAB sha256 LF} of the sorted list; the DSH plugin addresses its snapshot by it. */
    static String digest(List<PageFile> pages) {
        var text = new StringBuilder();
        pages.stream().sorted(Comparator.comparing(PageFile::path)).forEach(p -> text.append(p.path()).append('\t').append(p.sha256()).append('\n'));
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static void requireDeclaredPages(Manifest manifest, List<PageFile> pages) {
        var paths = new HashSet<String>();
        for (var p : pages) paths.add(p.path());
        for (var page : manifest.pages())
            if (!paths.contains(page.path())) throw invalid("app.json 声明的页面 " + page.path() + " 不在发布的页面文件中", "manifest.pages");
    }

    private static Map<String, String> hashes(List<PageFile> pages) {
        var map = new TreeMap<String, String>();
        for (var p : pages) map.put(p.path(), p.sha256());
        return map;
    }

    private static Changes changes(Map<String, String> before, Map<String, String> after) {
        var added = new ArrayList<String>(); var changed = new ArrayList<String>(); var removed = new ArrayList<String>();
        for (var e : new TreeMap<>(after).entrySet()) {
            if (!before.containsKey(e.getKey())) added.add(e.getKey());
            else if (!before.get(e.getKey()).equals(e.getValue())) changed.add(e.getKey());
        }
        for (var name : new TreeSet<>(before.keySet())) if (!after.containsKey(name)) removed.add(name);
        return new Changes(List.copyOf(added), List.copyOf(changed), List.copyOf(removed));
    }

    // ---- rows ---------------------------------------------------------------------------------------------

    private PublishPlanView insert(RequestActor actor, UUID tenant, UUID app, String kind, UUID revision, List<PageFile> pages, String digest,
                                   ReleaseRow base, int baseSchemaVersion, int devSchemaVersion, UUID schemaPlan, Summary summary, boolean blocked) {
        UUID id = UUID.randomUUID();
        Instant created = Instant.now(), expires = created.plus(PLAN_TTL);
        jdbc.update("INSERT INTO " + table("publish_plans") + " (id, tenant_id, app_id, kind, revision_id, pages, pages_digest, base_release_id,"
                        + " base_schema_version, dev_schema_version, schema_plan_id, summary, blocked, status, created_by, created_at, expires_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb, ?, 'PENDING', ?, ?, ?)",
                id, tenant, app, kind, revision, DataJson.write(pages), digest, base == null ? null : base.id(), baseSchemaVersion, devSchemaVersion,
                schemaPlan, DataJson.write(summary), blocked, actor.principalId(), Timestamp.from(created), Timestamp.from(expires));
        return planRow(tenant, app, id, false).view();
    }

    private record PlanRow(UUID id, String kind, String status, UUID revisionId, List<PageFile> pages, String pagesDigest, UUID baseReleaseId,
                           int baseSchemaVersion, int devSchemaVersion, UUID schemaPlanId, Summary summary, boolean blocked,
                           Instant createdAt, Instant expiresAt, UUID releaseId) {
        PublishPlanView view() {
            return new PublishPlanView(id, kind, status, revisionId, pagesDigest, baseReleaseId, summary.baseReleaseNumber(), summary.rollbackOf(),
                    summary.rollbackOfNumber(), summary.functions(), summary.pages(), summary.schema(), summary.warnings(), blocked, summary.unchanged(),
                    createdAt, expiresAt, releaseId);
        }
    }
    private PlanRow planRow(UUID tenant, UUID app, UUID planId, boolean lock) {
        var rows = jdbc.query("SELECT * FROM " + table("publish_plans") + " WHERE id = ? AND tenant_id = ? AND app_id = ?" + (lock ? " FOR UPDATE" : ""), (r, n) ->
                new PlanRow(r.getObject("id", UUID.class), r.getString("kind"), r.getString("status"), r.getObject("revision_id", UUID.class),
                        List.of(DataJson.read(r.getString("pages"), PageFile[].class)), r.getString("pages_digest"), r.getObject("base_release_id", UUID.class),
                        r.getInt("base_schema_version"), r.getInt("dev_schema_version"), r.getObject("schema_plan_id", UUID.class),
                        DataJson.read(r.getString("summary"), Summary.class), r.getBoolean("blocked"), r.getTimestamp("created_at").toInstant(),
                        r.getTimestamp("expires_at").toInstant(), r.getObject("release_id", UUID.class)), planId, tenant, app);
        if (rows.isEmpty()) throw new PlatformException(ErrorCode.NOT_FOUND, "发布计划不存在", detail("rule", "unknown_plan"));
        return rows.getFirst();
    }

    private record ReleaseRow(UUID id, int number, String kind, UUID revisionId, List<PageFile> pages, String pagesDigest, int schemaVersion,
                              int devSchemaVersion, UUID rollbackOf, Integer rollbackOfNumber, UUID createdBy, Instant createdAt, boolean current) {}
    private String releaseSql() {
        return "SELECT r.*, o.number AS rollback_of_number, (e.release_id = r.id) AS is_current FROM " + table("app_releases") + " r LEFT JOIN "
                + table("app_releases") + " o ON o.id = r.rollback_of LEFT JOIN " + table("app_environments")
                + " e ON e.app_id = r.app_id AND e.environment = 'prod'";
    }
    private ReleaseRow releaseRow(ResultSet r, int n) throws SQLException {
        int rollbackNumber = r.getInt("rollback_of_number");
        Integer rollbackOfNumber = r.wasNull() ? null : rollbackNumber;
        return new ReleaseRow(r.getObject("id", UUID.class), r.getInt("number"), r.getString("kind"), r.getObject("revision_id", UUID.class),
                List.of(DataJson.read(r.getString("pages"), PageFile[].class)), r.getString("pages_digest"), r.getInt("schema_version"),
                r.getInt("dev_schema_version"), r.getObject("rollback_of", UUID.class), rollbackOfNumber, r.getObject("created_by", UUID.class),
                r.getTimestamp("created_at").toInstant(), r.getBoolean("is_current"));
    }
    private ReleaseRow row(UUID tenant, UUID app, UUID id) {
        var rows = jdbc.query(releaseSql() + " WHERE r.id = ? AND r.tenant_id = ? AND r.app_id = ?", this::releaseRow, id, tenant, app);
        if (rows.isEmpty()) throw new PlatformException(ErrorCode.NOT_FOUND, "发布不存在", detail("rule", "unknown_release"));
        return rows.getFirst();
    }
    private ReleaseRow currentRow(UUID tenant, UUID app) {
        var rows = jdbc.query(releaseSql() + " WHERE r.tenant_id = ? AND r.app_id = ? AND e.release_id = r.id", this::releaseRow, tenant, app);
        return rows.isEmpty() ? null : rows.getFirst();
    }
    private ReleaseView view(UUID tenant, UUID app, ReleaseRow r) {
        return new ReleaseView(r.id(), r.number(), r.kind(), r.revisionId(), revisions.content(tenant, app, r.revisionId()).manifest(), r.pagesDigest(),
                r.pages().size(), r.schemaVersion(), r.rollbackOf(), r.rollbackOfNumber(), r.current(), r.createdBy(), r.createdAt());
    }

    private String table(String name) { return data.controlTable(name); }
    private static PlatformException conflict(String message, String rule) { return new PlatformException(ErrorCode.CONFLICT, message, detail("rule", rule)); }
    private static PlatformException invalid(String message, String path) {
        return new PlatformException(ErrorCode.VALIDATION_ERROR, message, detail("path", path, "rule", "publish"));
    }
}
