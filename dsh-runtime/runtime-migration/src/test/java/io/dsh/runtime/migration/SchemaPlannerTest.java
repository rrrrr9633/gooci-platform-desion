package io.dsh.runtime.migration;

import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.contract.SchemaModel.*;
import io.dsh.runtime.migration.SchemaPlanner.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SchemaPlannerTest {
    static final UUID PLAN = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static Field text(String name) { return new Field(name, Kind.TEXT, false, true, true, false); }
    static Field required(String name, Kind kind) { return new Field(name, kind, true, true, true, false); }
    static Field renamed(String name, Kind kind, String from) { return new Field(name, kind, false, true, true, false, null, null, null, from); }
    static Field status(String... values) {
        return new Field("status", Kind.ENUM, true, true, true, false, null, Arrays.stream(values).map(v -> new Option(v, v)).toList(), null, null);
    }
    static Field ref(String name, String target) { return new Field(name, Kind.REF, false, true, true, false, null, null, target, null); }
    static Definition entity(String name, Field... fields) { return new Definition(name, List.of(fields)); }
    static Result plan(Current current, PlanRequest request) { return SchemaPlanner.plan(current, request, PLAN); }
    static Current empty() { return new Current(0, List.of()); }
    /** Apply a result as the next current state, as the service does after a successful apply. */
    static Current next(Current current, Result result) {
        return new Current(current.version() + 1, result.entities());
    }
    static List<String> actions(Result r) { return r.steps().stream().map(s -> s.action() + ":" + s.entity() + (s.field() == null ? "" : "." + s.field())).toList(); }
    static Category category(Result r, String action) { return r.steps().stream().filter(s -> s.action().equals(action)).findFirst().orElseThrow().category(); }
    static PlatformException rejected(Runnable work) { return assertThrows(PlatformException.class, work::run); }

    Current base() {
        var inventory = new Definition("inventory", List.of(required("sku", Kind.TEXT), required("available", Kind.INTEGER)),
                null, List.of(new Index(List.of("sku"), true)), null);
        var orders = entity("orders", ref("inventory", "inventory"), required("quantity", Kind.INTEGER), status("draft", "approved"), text("note"));
        return next(empty(), plan(empty(), new PlanRequest(List.of(inventory, orders), null)));
    }

    @Test void createsEntitiesWithIndexesAndValidatesReferences() {
        var r = plan(empty(), new PlanRequest(List.of(entity("a", ref("b", "b")), entity("b", text("x"))), null));
        assertEquals(List.of("create_entity:a", "create_entity:b"), actions(r));
        assertEquals(List.of("a", "b"), r.entities().stream().map(EntityState::table).toList(), "tables are named after their entities");
        rejected(() -> plan(empty(), new PlanRequest(List.of(entity("a", ref("owner", "_users"))), null)));
        rejected(() -> plan(empty(), new PlanRequest(List.of(entity("dsh_internal", text("x"))), null)));
        var error = rejected(() -> plan(empty(), new PlanRequest(List.of(entity("a", ref("b", "missing"))), null)));
        assertEquals("entities.a.fields.b.target", error.details().get("path"));
        rejected(() -> plan(empty(), new PlanRequest(List.of(entity("a", text("x")), entity("a", text("y"))), null)));
        var current = base();
        assertEquals(1, current.entities().stream().filter(e -> e.definition().name().equals("inventory")).findFirst().orElseThrow().indexes().size());
    }

    @Test void classifiesFieldChangesAndKeepsNamesDeterministic() {
        var current = base();
        var target = List.of(
                current.entities().get(0).definition(),
                entity("orders", ref("inventory", "inventory"), new Field("quantity", Kind.DECIMAL, true, true, true, false),
                        status("draft", "approved", "shipped"), required("remark", Kind.TEXT), text("customer")));
        var r = plan(current, new PlanRequest(target, null));
        assertEquals(Category.DATA_CHECK, category(r, "widen_type"));
        assertEquals(Category.SAFE, category(r, "enum_options"));
        assertEquals(Category.APPROVAL, category(r, "deprecate_field"));
        assertTrue(actions(r).contains("deprecate_field:orders.note"));
        assertTrue(actions(r).contains("add_field:orders.remark"));
        assertEquals(Category.DATA_CHECK, r.steps().stream().filter(s -> "remark".equals(s.field())).findFirst().orElseThrow().category());
        assertEquals(Category.SAFE, r.steps().stream().filter(s -> "customer".equals(s.field())).findFirst().orElseThrow().category());
        assertEquals(actions(r), actions(plan(current, new PlanRequest(target, null))));
        var removed = plan(current, new PlanRequest(List.of(current.entities().get(0).definition(),
                entity("orders", ref("inventory", "inventory"), required("quantity", Kind.INTEGER), status("draft"), text("note"))), null));
        assertEquals(Category.APPROVAL, category(removed, "enum_options"));
        var error = rejected(() -> plan(current, new PlanRequest(List.of(current.entities().get(0).definition(),
                entity("orders", ref("inventory", "inventory"), new Field("quantity", Kind.TEXT, true, true, true, false), status("draft", "approved"), text("note"))), null)));
        assertTrue(error.getMessage().contains("INTEGER"), error.getMessage());
    }

    @Test void renamesKeepDataAndIndexesFollowRenamedFields() {
        var current = base();
        var inventory = new Definition("stock", List.of(renamed("code", Kind.TEXT, "sku"), required("available", Kind.INTEGER)),
                null, List.of(new Index(List.of("code"), true)), "inventory");
        var withRequired = new Definition("stock", List.of(
                new Field("code", Kind.TEXT, true, true, true, false, null, null, null, "sku"), required("available", Kind.INTEGER)),
                null, List.of(new Index(List.of("code"), true)), "inventory");
        var orders = entity("orders", ref("inventory", "stock"), required("quantity", Kind.INTEGER), status("draft", "approved"), text("note"));
        var r = plan(current, new PlanRequest(List.of(withRequired, orders), null));
        assertEquals(List.of("rename_entity:stock", "rename_field:stock.code"), actions(r).stream().filter(a -> a.startsWith("rename")).toList());
        var renamedEntity = r.entities().stream().filter(e -> e.definition().name().equals("stock")).findFirst().orElseThrow();
        assertEquals("stock", renamedEntity.table(), "renaming an entity renames its table");
        assertEquals(current.entities().get(0).id(), renamedEntity.id(), "the resource id is stable across renames");
        var swappedOrders = new Definition("inventory", List.of(ref("inventory", "orders"), required("quantity", Kind.INTEGER), status("draft", "approved"), text("note")),
                null, null, "orders");
        var swap = plan(current, new PlanRequest(List.of(new Definition("orders", current.entities().get(0).definition().fields(), null,
                current.entities().get(0).definition().indexes(), "inventory"), swappedOrders), null));
        assertEquals(List.of("rename_entity:orders", "rename_entity:inventory"), actions(swap).stream().filter(a -> a.startsWith("rename_entity")).toList());
        assertFalse(actions(r).stream().anyMatch(a -> a.contains("index")), "index follows the renamed field: " + actions(r));
        var orphan = rejected(() -> plan(current, new PlanRequest(List.of(inventory, entity("orders", ref("inventory", "inventory"),
                required("quantity", Kind.INTEGER), status("draft", "approved"), text("note"))), null)));
        assertTrue(orphan.getMessage().contains("inventory"));
        var collision = rejected(() -> plan(current, new PlanRequest(List.of(current.entities().get(0).definition(),
                entity("orders", ref("inventory", "inventory"), renamed("note", Kind.INTEGER, "quantity"), status("draft", "approved"))), null)));
        assertEquals("schema", collision.details().get("rule"));
    }

    @Test void deprecationIsTwoPhaseAndRestorable() {
        var current = base();
        var inventory = current.entities().get(0).definition();
        var withoutNote = entity("orders", ref("inventory", "inventory"), required("quantity", Kind.INTEGER), status("draft", "approved"));
        var deprecated = plan(current, new PlanRequest(List.of(inventory, withoutNote), null));
        rejected(() -> plan(current, new PlanRequest(List.of(inventory, withoutNote), List.of("orders.note"))));
        var v2 = next(current, deprecated);
        var purge = plan(v2, new PlanRequest(List.of(inventory, withoutNote), List.of("orders.note")));
        assertEquals(List.of("purge_field:orders.note"), actions(purge));
        var restored = plan(v2, new PlanRequest(List.of(inventory, base().entities().get(1).definition()), null));
        assertEquals(List.of("restore_field:orders.note"), actions(restored));
        rejected(() -> plan(v2, new PlanRequest(List.of(inventory, entity("orders", ref("inventory", "inventory"),
                required("quantity", Kind.INTEGER), status("draft", "approved"), new Field("note", Kind.BOOLEAN, false, true, true, false))), null)));
        var entityGone = plan(current, new PlanRequest(List.of(inventory), null));
        assertTrue(actions(entityGone).contains("deprecate_entity:orders"));
        var v3 = next(current, entityGone);
        var back = plan(v3, new PlanRequest(List.of(inventory, base().entities().get(1).definition()), null));
        assertTrue(actions(back).contains("restore_entity:orders"));
        var referenced = rejected(() -> plan(next(v3, plan(v3, new PlanRequest(List.of(), null))), new PlanRequest(List.of(), List.of("inventory"))));
        assertTrue(referenced.getMessage().contains("orders"), referenced.getMessage());
        assertEquals(List.of("purge_entity:orders"), actions(plan(v3, new PlanRequest(List.of(inventory), List.of("orders")))));
    }

    @Test void unchangedDesiredStateHasNoSteps() {
        var current = base();
        var unchanged = plan(current, new PlanRequest(current.entities().stream().map(EntityState::definition).toList(), null));
        assertTrue(unchanged.ops().isEmpty(), actions(unchanged).toString());
    }
}
