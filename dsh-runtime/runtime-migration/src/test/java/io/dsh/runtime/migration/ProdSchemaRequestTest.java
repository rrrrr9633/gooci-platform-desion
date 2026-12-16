package io.dsh.runtime.migration;

import io.dsh.runtime.contract.AppModel.PageFile;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.contract.SchemaModel.*;
import io.dsh.runtime.migration.SchemaPlanner.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static io.dsh.runtime.migration.SchemaPlannerTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Prod plans rebuilt from dev history: renames stay renames, contractions are two-phase. */
class ProdSchemaRequestTest {
    /** Dev environment: applies plans in order and records them as the service stores them. */
    static final class Dev {
        Current current = empty();
        final List<ProdSchemaRequest.History> history = new ArrayList<>();
        Dev apply(Definition... entities) { return apply(null, entities); }
        Dev apply(List<String> purge, Definition... entities) {
            var request = new PlanRequest(List.of(entities), purge);
            var result = SchemaPlanner.plan(current, request, UUID.randomUUID());
            history.add(new ProdSchemaRequest.History(request, result.steps()));
            current = next(current, result);
            return this;
        }
        int version() { return current.version(); }
    }
    /** Prod environment: aligned to a dev version by each publish. */
    static final class Prod {
        Current current = empty();
        int aligned = 0;
        Result publish(Dev dev) {
            var request = ProdSchemaRequest.compose(current, dev.history.subList(aligned, dev.history.size()), dev.current);
            var result = SchemaPlanner.plan(current, request, UUID.randomUUID());
            current = next(current, result);
            aligned = dev.version();
            return result;
        }
    }
    static Definition renamedEntity(String name, String from, Field... fields) { return new Definition(name, List.of(fields), null, null, from); }

    @Test void renamesAcrossSeveralDevVersionsArePublishedAsRenames() {
        var dev = new Dev().apply(entity("inventory", required("sku", Kind.TEXT), required("available", Kind.INTEGER)),
                entity("orders", ref("inventory", "inventory"), required("qty", Kind.INTEGER), text("note")));
        var prod = new Prod();
        assertEquals(List.of("create_entity:inventory", "create_entity:orders"), actions(prod.publish(dev)));
        // v2 renames a table and a field; v3 renames the table again and drops a field.
        dev.apply(renamedEntity("stock", "inventory", required("sku", Kind.TEXT), required("available", Kind.INTEGER)),
                entity("orders", ref("inventory", "stock"), renamed("quantity", Kind.INTEGER, "qty"), text("note")));
        dev.apply(renamedEntity("goods", "stock", required("sku", Kind.TEXT), required("available", Kind.INTEGER)),
                entity("orders", ref("inventory", "goods"), required("quantity", Kind.INTEGER)));
        var published = prod.publish(dev);
        var steps = actions(published);
        assertTrue(steps.contains("rename_entity:goods"), steps.toString());
        assertTrue(steps.contains("rename_field:orders.quantity"), steps.toString());
        assertTrue(steps.contains("deprecate_field:orders.note"), steps.toString());
        assertTrue(steps.stream().noneMatch(s -> s.startsWith("create_entity") || s.startsWith("deprecate_entity") || s.startsWith("add_field")), steps.toString());
        var goods = prod.current.entities().stream().filter(e -> e.definition().name().equals("goods")).findFirst().orElseThrow();
        assertEquals("goods", goods.table(), "the prod table follows the entity name");
        // Already aligned: publishing again changes nothing.
        assertEquals(List.of(), actions(prod.publish(dev)));
    }

    @Test void swapsInOnePlanStaySwaps() {
        var dev = new Dev().apply(entity("a", text("x")), entity("b", text("y")));
        var prod = new Prod(); prod.publish(dev);
        dev.apply(renamedEntity("a", "b", text("y")), renamedEntity("b", "a", text("x")));
        var steps = actions(prod.publish(dev));
        assertEquals(2, steps.stream().filter(s -> s.startsWith("rename_entity")).count(), steps.toString());
        assertTrue(steps.stream().noneMatch(s -> s.startsWith("add_field") || s.startsWith("deprecate")), steps.toString());
    }

    @Test void contractionsArePurgedOnlyAfterProdDeprecatedThemEarlier() {
        var dev = new Dev().apply(entity("orders", required("sku", Kind.TEXT), text("note")), entity("legacy", text("x")));
        var prod = new Prod(); prod.publish(dev);
        // Dev deprecates and purges in consecutive versions; prod has seen neither.
        dev.apply(entity("orders", required("sku", Kind.TEXT)));
        dev.apply(List.of("orders.note", "legacy"), entity("orders", required("sku", Kind.TEXT)));
        var first = actions(prod.publish(dev));
        assertTrue(first.contains("deprecate_field:orders.note") && first.contains("deprecate_entity:legacy"), first.toString());
        assertTrue(first.stream().noneMatch(s -> s.startsWith("purge")), "prod deprecates first: " + first);
        // The next publish completes the contraction, even without further dev changes.
        var second = actions(prod.publish(dev));
        assertTrue(second.contains("purge_field:orders.note") && second.contains("purge_entity:legacy"), second.toString());
        assertEquals(List.of(), actions(prod.publish(dev)));
    }

    @Test void restoredItemsAreRestoredAndNewOnesCreated() {
        var dev = new Dev().apply(entity("orders", required("sku", Kind.TEXT), text("note")));
        var prod = new Prod(); prod.publish(dev);
        dev.apply(entity("orders", required("sku", Kind.TEXT)));
        prod.publish(dev);
        dev.apply(entity("orders", required("sku", Kind.TEXT), text("note"), text("customer")), entity("payments", text("ref")));
        var steps = actions(prod.publish(dev));
        assertTrue(steps.contains("restore_field:orders.note") && steps.contains("add_field:orders.customer") && steps.contains("create_entity:payments"), steps.toString());
    }

    @Test void pageListsAreValidatedAndDigestedByPath() {
        String sha = "a".repeat(64);
        var pages = PublishService.pages(List.of(new PageFile("main.js", sha, 10L), new PageFile("index.html", sha, 20L), new PageFile("lib/ui.js", sha, 0L)));
        assertEquals(List.of("index.html", "lib/ui.js", "main.js"), pages.stream().map(PageFile::path).toList());
        assertEquals(PublishService.digest(pages), PublishService.digest(List.of(pages.get(2), pages.get(0), pages.get(1))), "order does not matter");
        assertEquals(64, PublishService.digest(pages).length());
        for (String path : List.of("../x.html", "/abs.html", "a//b.html", ".hidden.html", "_sdk/app.js", "__gooci/x.js", "page.exe", "x.HTML", "a b.html"))
            assertFalse(PublishService.pagePath(path), path);
        assertTrue(PublishService.pagePath("vendor/preact.mjs") && PublishService.pagePath("assets/logo.svg"));
        var error = assertThrows(PlatformException.class, () -> PublishService.pages(List.of(new PageFile("main.js", sha, 1L))));
        assertEquals("pages", error.details().get("path"), "at least one html page");
        assertThrows(PlatformException.class, () -> PublishService.pages(List.of(new PageFile("index.html", "A".repeat(64), 1L))));
        assertThrows(PlatformException.class, () -> PublishService.pages(List.of(new PageFile("index.html", sha, 1L), new PageFile("index.html", sha, 2L))));
        assertThrows(PlatformException.class, () -> PublishService.pages(List.of(new PageFile("index.html", sha, PublishService.MAX_PAGE_BYTES + 1))));
        assertThrows(PlatformException.class, () -> PublishService.pages(List.of(new PageFile("index.html", sha, PublishService.MAX_PAGE_BYTES),
                new PageFile("a.png", sha, PublishService.MAX_PAGE_BYTES), new PageFile("b.png", sha, 1L))));
    }
}
