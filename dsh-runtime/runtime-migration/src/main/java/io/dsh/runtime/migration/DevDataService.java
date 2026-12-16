package io.dsh.runtime.migration;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.AppModel.*;
import io.dsh.runtime.contract.DataModel.Environment;
import io.dsh.runtime.contract.DataModel.Query;
import io.dsh.runtime.control.AppRevisionService;
import io.dsh.runtime.control.ControlService;
import io.dsh.runtime.persistence.DataJson;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static io.dsh.runtime.persistence.DataRules.detail;

/**
 * Application data read in the API process without a Worker: dev reads for page previews ({@code app.query}, limited
 * to entities with {@code pageRead}) and developer inspection, persistent dev seed rows, and prod page queries of a
 * publish link (always under the published revision's {@code pageRead}). Field readability and column privileges are
 * the same as in function runs.
 */
public final class DevDataService {
    private static final int MAX_SEED_ENTITIES = 16, MAX_SEED_ROWS = 50, MAX_SEED_BYTES = 64 * 1024;
    private final DataResourceService data;
    private final AppRevisionService revisions;
    private final ControlService control;

    /** {@code page: true} applies the page rule: the entity must have {@code pageRead: true} in app.json. */
    public record QueryRequest(Query query, Boolean page) {}
    /** Rows per entity, inserted in the given order in one transaction. */
    public record SeedRequest(LinkedHashMap<String, List<Map<String, Object>>> seed) {}
    /** A page query through a publish link; the page rule always applies. */
    public record PublishedQuery(Query query) {}

    public DevDataService(DataResourceService data, AppRevisionService revisions, ControlService control) {
        this.data = data; this.revisions = revisions; this.control = control;
    }

    public static QueryRequest parseQuery(String body) { return SchemaService.strict(body, QueryRequest.class); }
    public static SeedRequest parseSeed(String body) { return SchemaService.strict(body, SeedRequest.class); }
    public static PublishedQuery parsePublishedQuery(String body) { return SchemaService.strict(body, PublishedQuery.class); }

    /** Rows, or {@code {rows, total}} with {@code withTotal}, exactly as {@code ctx.db.select} would return them. */
    public Map<String, Object> query(RequestActor actor, UUID tenant, UUID app, String entity, QueryRequest request) {
        long arrival = System.nanoTime();
        if (request == null) throw invalid("请求体为空", "body");
        control.authorizeAppData(actor, tenant, app, "data:read");
        var manifest = manifest(actor, tenant, app);
        var access = data.executionAccess(actor, tenant, app, Environment.dev);
        if (Boolean.TRUE.equals(request.page())) pageRule(manifest, entity);
        return read(access, entity, request.query(), arrival);
    }

    /** Prod page query for a publish link, as the DSH service: only entities the published app.json opens to pages. */
    public Map<String, Object> publishedQuery(RequestActor actor, UUID tenant, UUID app, String entity, PublishedQuery request) {
        long arrival = System.nanoTime();
        if (request == null) throw invalid("请求体为空", "body");
        pageRule(revisions.publishedManifest(actor, tenant, app), entity);
        return read(data.publishAccess(actor, tenant, app), entity, request.query(), arrival);
    }

    private static void pageRule(Manifest manifest, String entity) {
        var policy = manifest.entities() == null ? null : manifest.entities().get(entity);
        if (policy == null || !Boolean.TRUE.equals(policy.pageRead())) throw new PlatformException(ErrorCode.FORBIDDEN,
                "页面不能直接查询实体 " + safe(entity) + "：app.json 的 entities 没有为它开放 pageRead",
                detail("entity", safe(entity), "rule", "page_read", "hint",
                        "在 app.json 的 entities 中加入 \"" + safe(entity) + "\": {\"pageRead\": true}，或改由函数返回数据"));
    }

    private Map<String, Object> read(io.dsh.runtime.persistence.DataAccess access, String entity, Query query, long arrival) {
        Query q = query == null ? Query.all() : query;
        try (var session = data.session(access, true, 5000, arrival)) {
            Object rows = Boolean.TRUE.equals(q.withTotal()) ? session.page(entity, q) : session.select(entity, q);
            session.commit(rows);
            var out = new LinkedHashMap<String, Object>();
            if (rows instanceof Map<?, ?> paged) { out.put("rows", paged.get("rows")); out.put("total", paged.get("total")); }
            else out.put("rows", rows);
            return out;
        }
    }

    /** Persistent dev rows; all or nothing. Returns the new ids per entity in order. */
    public Map<String, Object> seed(RequestActor actor, UUID tenant, UUID app, SeedRequest request) {
        long arrival = System.nanoTime();
        if (request == null) throw invalid("请求体为空", "body");
        var seed = request.seed();
        if (seed == null || seed.isEmpty()) throw invalid("seed 为 {实体: [行, …]}，至少一行", "seed");
        int total = 0;
        for (var rows : seed.values()) {
            if (rows == null || rows.isEmpty() || rows.stream().anyMatch(Objects::isNull)) throw invalid("seed 中每个实体需要至少一行对象", "seed");
            total += rows.size();
        }
        if (seed.size() > MAX_SEED_ENTITIES || total > MAX_SEED_ROWS) throw invalid("seed 最多 " + MAX_SEED_ENTITIES + " 个实体、共 " + MAX_SEED_ROWS + " 行", "seed");
        if (DataJson.write(seed).getBytes(StandardCharsets.UTF_8).length > MAX_SEED_BYTES) throw invalid("seed 不能超过 64 KiB", "seed");
        control.authorizeAppData(actor, tenant, app, "data:write");
        manifest(actor, tenant, app);
        var access = data.executionAccess(actor, tenant, app, Environment.dev);
        var inserted = new LinkedHashMap<String, List<String>>();
        try (var session = data.session(access, false, 10000, arrival)) {
            for (var entry : seed.entrySet()) {
                var ids = new ArrayList<String>();
                for (int i = 0; i < entry.getValue().size(); i++) {
                    try { ids.add(String.valueOf(session.insert(entry.getKey(), entry.getValue().get(i)).get("id"))); }
                    catch (PlatformException error) { throw located(error, "seed." + safe(entry.getKey()) + "[" + i + "]"); }
                }
                inserted.put(entry.getKey(), ids);
            }
            session.commit(inserted);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("inserted", inserted); out.put("rows", total);
        return out;
    }

    private Manifest manifest(RequestActor actor, UUID tenant, UUID app) {
        return revisions.currentManifest(actor, tenant, app, "dev").orElseThrow(() -> new PlatformException(ErrorCode.NOT_FOUND,
                "dev 环境还没有应用修订", Map.of("rule", "no_revision", "hint", "先提交 app.json 与函数源码生成 dev 修订")));
    }
    /** Keep the row position of a seed failure; the message stays the host's diagnostic. */
    private static PlatformException located(PlatformException error, String path) {
        if (error.details().isEmpty()) return error;
        var details = new LinkedHashMap<>(error.details()); details.put("path", path);
        return new PlatformException(error.code(), error.getMessage(), details);
    }
    private static String safe(String name) { return name != null && name.matches("[a-z][a-z0-9_]{0,62}") ? name : "?"; }
    private static PlatformException invalid(String message, String field) {
        return new PlatformException(ErrorCode.VALIDATION_ERROR, message, detail("field", field, "rule", "dev_data"));
    }
}
