package io.dsh.runtime.migration;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.control.ControlService;
import io.dsh.runtime.control.AppRevisionService;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;

/** Physical application deletion. Keep the catalog until every external datasource has been cleaned,
 * so a failed/cancelled request can retry the same binding identifiers without losing its cleanup targets. */
public final class AppDeletionService {
    private final DataResourceService data;
    private final ControlService control;
    private final AppRevisionService revisions;
    public AppDeletionService(DataResourceService data, ControlService control, AppRevisionService revisions) {
        this.data = data; this.control = control; this.revisions = revisions;
    }

    public record Artifacts(List<String> pageDigests, List<String> retainedPageDigests) {}

    /** The plugin persists this before deletion, including old releases and unapplied publish plans. */
    public Artifacts artifacts(RequestActor actor, UUID tenant, UUID app) {
        // A tenant manager can re-read remaining references after DELETE (or a lost response).
        if (control.isAppActive(tenant, app)) control.authorizePublish(actor, tenant, app);
        else control.authorizeTenantData(actor, tenant);
        var jdbc = data.controlJdbc();
        var hashes = jdbc.queryForList("SELECT DISTINCT pages_digest FROM " + data.controlTable("publish_plans")
                + " WHERE tenant_id=? AND app_id=?", String.class, tenant, app);
        var retained = jdbc.queryForList("SELECT DISTINCT pages_digest FROM " + data.controlTable("publish_plans")
                + " WHERE tenant_id=? AND app_id<>?", String.class, tenant, app);
        return new Artifacts(hashes, retained);
    }

    public void delete(RequestActor actor, UUID tenant, UUID app) {
        control.authorizePublish(actor, tenant, app);
        var tx = new TransactionTemplate(data.controlTx().getTransactionManager());
        tx.setTimeout(120);
        List<UUID> removed = tx.execute(status -> {
            data.lock(tenant);
            var jdbc = data.controlJdbc();
            // Also serialize with revision saves, which lock the application row.
            jdbc.queryForList("SELECT id FROM " + data.controlTable("apps") + " WHERE tenant_id=? AND id=? FOR UPDATE", UUID.class, tenant, app);
            control.authorizePublish(actor, tenant, app);
            data.deleteAppBindings(tenant, app);
            var ids = jdbc.queryForList("SELECT id FROM " + data.controlTable("app_revisions") + " WHERE tenant_id=? AND app_id=?", UUID.class, tenant, app);
            var blobs = jdbc.queryForList("SELECT DISTINCT f.sha256 FROM " + data.controlTable("app_revision_functions")
                    + " f JOIN " + data.controlTable("app_revisions") + " r ON r.id=f.revision_id WHERE r.tenant_id=? AND r.app_id=?", String.class, tenant, app);
            for (String table : List.of("app_environments", "app_releases", "publish_plans"))
                jdbc.update("DELETE FROM " + data.controlTable(table) + " WHERE tenant_id=? AND app_id=?", tenant, app);
            jdbc.update("DELETE FROM " + data.controlTable("schema_versions") + " WHERE binding_id IN (SELECT id FROM "
                    + data.controlTable("data_bindings") + " WHERE tenant_id=? AND app_id=?)", tenant, app);
            for (String table : List.of("schema_plans", "data_resources"))
                jdbc.update("DELETE FROM " + data.controlTable(table) + " WHERE tenant_id=? AND app_id=?", tenant, app);
            jdbc.update("DELETE FROM " + data.controlTable("app_revision_functions") + " WHERE revision_id IN (SELECT id FROM "
                    + data.controlTable("app_revisions") + " WHERE tenant_id=? AND app_id=?)", tenant, app);
            jdbc.update("DELETE FROM " + data.controlTable("app_revisions") + " WHERE tenant_id=? AND app_id=?", tenant, app);
            for (String hash : blobs) jdbc.update("DELETE FROM " + data.controlTable("app_blobs")
                    + " b WHERE b.tenant_id=? AND b.sha256=? AND NOT EXISTS (SELECT 1 FROM " + data.controlTable("app_revision_functions")
                    + " f WHERE f.tenant_id=b.tenant_id AND f.sha256=b.sha256)", tenant, hash);
            for (String table : List.of("data_bindings", "app_grants"))
                jdbc.update("DELETE FROM " + data.controlTable(table) + " WHERE tenant_id=? AND app_id=?", tenant, app);
            jdbc.update("DELETE FROM " + data.controlTable("apps") + " WHERE tenant_id=? AND id=?", tenant, app);
            return ids;
        });
        revisions.forgetRevisions(removed);
    }
}
