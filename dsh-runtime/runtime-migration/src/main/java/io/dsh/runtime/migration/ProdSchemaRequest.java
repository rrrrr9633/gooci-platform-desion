package io.dsh.runtime.migration;

import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.contract.SchemaModel.*;
import io.dsh.runtime.migration.SchemaPlanner.*;
import java.util.*;

/**
 * Desired prod state for a publish: the current dev definitions, with {@code renamedFrom} rebuilt from the dev plans
 * applied since prod was last aligned, so that a rename in dev is a rename in prod instead of a deprecation plus a
 * new table. Stored definitions drop {@code renamedFrom}; the applied plans' requests and steps keep it.
 */
final class ProdSchemaRequest {
    /** One applied dev plan: the request that was planned and the steps it produced. */
    record History(PlanRequest request, List<Step> steps) {}

    private ProdSchemaRequest() {}

    static PlanRequest compose(Current prod, List<History> history, Current dev) {
        // Lineage of every prod entity and field through the renames applied in dev, in order.
        var entityName = new LinkedHashMap<String, String>();
        var fieldName = new HashMap<String, Map<String, String>>();
        for (var e : prod.entities()) {
            entityName.put(e.definition().name(), e.definition().name());
            var fields = new LinkedHashMap<String, String>();
            for (var f : e.definition().fields()) fields.put(f.name(), f.name());
            for (var d : e.deprecatedFields()) fields.put(d.field().name(), d.field().name());
            fieldName.put(e.definition().name(), fields);
        }
        for (var h : history) {
            var targets = new HashMap<String, Definition>();
            if (h.request().entities() != null) for (var d : h.request().entities()) if (d != null && d.name() != null) targets.put(d.name(), d);
            var entityRenames = new HashMap<String, String>();
            var fieldRenames = new HashMap<String, Map<String, String>>();
            for (var step : h.steps()) {
                var target = targets.get(step.entity());
                if (target == null) continue;
                if ("rename_entity".equals(step.action()) && target.renamedFrom() != null) entityRenames.put(target.renamedFrom(), target.name());
                if ("rename_field".equals(step.action()) && target.fields() != null) for (var f : target.fields())
                    if (f != null && f.name() != null && f.name().equals(step.field()) && f.renamedFrom() != null)
                        fieldRenames.computeIfAbsent(target.name(), k -> new HashMap<>()).put(f.renamedFrom(), f.name());
            }
            // Renames of one plan happen at once (swaps included); field steps name the entity after its rename.
            entityName.replaceAll((origin, current) -> entityRenames.getOrDefault(current, current));
            entityName.forEach((origin, current) -> {
                var renames = fieldRenames.get(current);
                if (renames != null) fieldName.get(origin).replaceAll((field, now) -> renames.getOrDefault(now, now));
            });
        }
        var prodByName = new HashMap<String, EntityState>();
        for (var e : prod.entities()) prodByName.put(e.definition().name(), e);
        var origin = new HashMap<String, String>();
        entityName.forEach((p, current) -> origin.put(current, p));

        var entities = new ArrayList<Definition>();
        for (var e : dev.entities()) {
            if (e.deprecated()) continue;
            var d = e.definition();
            String from = origin.get(d.name());
            var source = from == null ? null : prodByName.get(from);
            // Only active prod items can be renamed; anything else is matched by name (restore) or created.
            boolean renamed = source != null && !source.deprecated() && !from.equals(d.name());
            var fieldOrigin = new HashMap<String, String>();
            if (source != null && !source.deprecated()) {
                var active = new HashSet<String>();
                for (var f : source.definition().fields()) active.add(f.name());
                fieldName.get(from).forEach((pf, now) -> { if (active.contains(pf)) fieldOrigin.put(now, pf); });
            }
            var fields = d.fields().stream().map(f -> {
                String pf = fieldOrigin.get(f.name());
                return pf == null || pf.equals(f.name()) ? f
                        : new Field(f.name(), f.type(), f.required(), f.readable(), f.writable(), f.unique(), f.label(), f.options(), f.target(), pf);
            }).toList();
            entities.add(new Definition(d.name(), fields, d.label(), d.indexes(), renamed ? from : null));
        }

        // Two-phase contraction: purge only what prod deprecated in an earlier version and dev no longer has at all.
        var devEntities = new HashMap<String, EntityState>();
        for (var e : dev.entities()) devEntities.put(e.definition().name(), e);
        var purge = new ArrayList<String>();
        for (var e : prod.entities()) {
            String p = e.definition().name(), current = entityName.get(p);
            var devEntity = devEntities.get(current);
            if (e.deprecated()) {
                if (devEntity == null) purge.add(p);
                continue;
            }
            if (devEntity == null || devEntity.deprecated()) continue;
            var devFields = new HashSet<String>();
            for (var f : devEntity.definition().fields()) devFields.add(f.name());
            for (var f : devEntity.deprecatedFields()) devFields.add(f.field().name());
            for (var f : e.deprecatedFields())
                if (!devFields.contains(fieldName.get(p).get(f.field().name()))) purge.add(current + "." + f.field().name());
        }
        return new PlanRequest(List.copyOf(entities), purge.isEmpty() ? null : List.copyOf(purge));
    }
}
