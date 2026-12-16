package io.dsh.runtime.control;

import io.dsh.runtime.contract.AppModel.*;
import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ManifestRulesTest {
    static Manifest manifest(Map<String, FunctionPolicy> functions) {
        return new Manifest("orders", " 订单管理 ", List.of(new Page("index.html", "订单列表")), functions,
                Map.of("orders", new EntityPolicy(true), "inventory", new EntityPolicy(null)));
    }

    @Test void normalizesValidManifest() {
        var m = ManifestRules.manifest(manifest(Map.of("zeta", new FunctionPolicy(null), "createOrder", new FunctionPolicy(" 下单 "))));
        assertEquals("订单管理", m.name());
        assertEquals(List.of("createOrder", "zeta"), List.copyOf(m.functions().keySet()));
        assertEquals("下单", m.functions().get("createOrder").description());
        assertNull(m.functions().get("zeta").description());
        assertEquals(true, m.entities().get("orders").pageRead());
        assertEquals(false, m.entities().get("inventory").pageRead(), "pageRead defaults to closed");
    }

    @Test void nullFunctionDeclarationMeansNoDescription() {
        var functions = new HashMap<String, FunctionPolicy>(); functions.put("createOrder", null);
        assertNull(ManifestRules.manifest(manifest(functions)).functions().get("createOrder").description());
    }

    @Test void rejectsBadNamesAndPathsWithPath() {
        var error = assertThrows(PlatformException.class, () -> ManifestRules.manifest(manifest(Map.of("Create-Order", new FunctionPolicy(null)))));
        assertEquals(ErrorCode.VALIDATION_ERROR, error.code());
        assertEquals("manifest.functions", error.details().get("path"));
        assertThrows(PlatformException.class, () -> ManifestRules.manifest(new Manifest("Orders", "x", null, null, null)));
        assertThrows(PlatformException.class, () -> ManifestRules.manifest(new Manifest("orders", "x", List.of(new Page("../secret.html", "x")), null, null)));
        assertThrows(PlatformException.class, () -> ManifestRules.manifest(new Manifest("orders", "x", null, null, Map.of("Bad-Entity", new EntityPolicy(true)))));
    }

    @Test void sourcesMustMatchDeclaredFunctionsAndLimits() {
        var m = ManifestRules.manifest(manifest(Map.of("createOrder", new FunctionPolicy(null))));
        var error = assertThrows(PlatformException.class, () -> ManifestRules.sources(m, Map.of("other", "export default () => 1")));
        assertTrue(error.getMessage().contains("createOrder") && error.getMessage().contains("other"), error.getMessage());
        assertThrows(PlatformException.class, () -> ManifestRules.sources(m, Map.of("createOrder", "")));
        assertThrows(PlatformException.class, () -> ManifestRules.sources(m, Map.of("createOrder", "x".repeat(ManifestRules.MAX_SOURCE_BYTES + 1))));
        assertEquals(1, ManifestRules.sources(m, Map.of("createOrder", "export default () => 1")).size());
    }

    @Test void strictParseReportsUnknownAndMistypedFieldPaths() {
        var unknown = assertThrows(PlatformException.class, () -> AppRevisionService.parse(
                "{\"manifest\":{\"code\":\"orders\",\"name\":\"x\",\"roles\":[]},\"functions\":{}}"));
        assertEquals("manifest.roles", unknown.details().get("path"), "roles are no longer part of app.json");
        var mistyped = assertThrows(PlatformException.class, () -> AppRevisionService.parse(
                "{\"manifest\":{\"code\":\"orders\",\"name\":\"x\",\"entities\":{\"orders\":{\"pageRead\":[\"clerk\"]}}},\"functions\":{}}"));
        assertEquals("manifest.entities.orders.pageRead", mistyped.details().get("path"), mistyped.getMessage());
        assertThrows(PlatformException.class, () -> AppRevisionService.parse("{\"manifest\":{},\"manifest\":{}}"));
    }
}
