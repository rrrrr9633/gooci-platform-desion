package com.gooci.console.service;

import com.gooci.console.common.BusinessException;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.web.OpsAiController;
import com.gooci.console.web.OpsAiController.Policy;
import com.gooci.console.web.OpsAiController.Rule;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Proxy;
import java.util.List;

/** Standalone JDK 21 checks. Run main with the backend test classpath; no live connections. */
public final class AiPolicyAccessTest {
    private static final ToolAccess.Actor MEMBER = new ToolAccess.Actor("user", "e", false);
    private static final ToolAccess.Actor ADMIN = new ToolAccess.Actor("admin", "e", true);
    private static final List<ToolAccess.Tool> CATALOG = List.of(
            tool("AI_HUB", true, false), tool(ToolAccess.ZHIGU_APP, true, true), tool("ERP", true, true));

    private static ToolAccess.Tool tool(String code, boolean online, boolean general) {
        return new ToolAccess.Tool(code, code, code, "/ext/" + code, online, general, false, null, 0, false);
    }

    private static void visible(ToolAccess.Actor actor, ToolAccess.Effective rights, String... expected) {
        var actual = ToolAccess.applyPolicy(CATALOG, rights).stream()
                .filter(t -> t.usable(actor)).map(ToolAccess.Tool::appCode).toList();
        if (!actual.equals(List.of(expected))) throw new AssertionError(rights + " returned " + actual);
    }

    private static void rejected(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("Expected rejection: " + type.getSimpleName());
    }

    private static void checkLaunch() {
        visible(ADMIN, new ToolAccess.Effective("OFF", false, false, null), "ERP");
        var legacy = new ToolAccess.Effective("LEGACY", false, false, null);
        visible(MEMBER, legacy, "ERP");
        visible(ADMIN, legacy, "AI_HUB", "ERP");
        visible(MEMBER, new ToolAccess.Effective("BOTH", false, true, "CLASSIC"), "AI_HUB", "ERP");
        visible(ADMIN, new ToolAccess.Effective("BOTH", true, false, "ZHIGU"), "AI_ZHIGU", "ERP");
        visible(MEMBER, new ToolAccess.Effective("BOTH", true, true, "ZHIGU"), "AI_HUB", "AI_ZHIGU", "ERP");
        visible(ADMIN, new ToolAccess.Effective("BOTH", false, false, null), "ERP");
        var rights = new ToolAccess.Effective("CLASSIC", false, true, "CLASSIC");
        var offline = ToolAccess.applyPolicy(List.of(tool("AI_HUB", false, true)), rights);
        if (offline.stream().anyMatch(t -> t.usable(ADMIN))) throw new AssertionError("Offline app allowed");
    }

    private static void checkScope() {
        var access = new ToolAccess(null) {
            @Override Actor actor(String id, boolean lock) { return MEMBER; }
        };
        rejected(ResponseStatusException.class, () -> access.effective("other", "user"));
        LoginUserHolder.clear();
        var controller = new OpsAiController(null, null, null);
        rejected(BusinessException.class, () -> controller.read("e"));
        rejected(BusinessException.class, () -> controller.options("e"));
        rejected(BusinessException.class, () -> controller.effective("e", "user"));
        rejected(BusinessException.class, () -> controller.save("e", new Policy("OFF", null, List.of())));
    }

    private static void checkValidation() {
        LoginUserHolder.setScope("ops");
        LoginUserHolder.setUserId("operator");
        var db = new JdbcTemplate() {
            int locks;
            @Override public <T> List<T> queryForList(String sql, Class<T> type, Object... args) {
                if (!sql.endsWith(" FOR UPDATE") || !"e".equals(args[0])) throw new AssertionError(sql);
                locks++;
                return List.of(type.cast("e"));
            }
            @Override public int update(String sql, Object... args) {
                throw new AssertionError("Invalid configuration reached write: " + sql);
            }
        };
        OpsService ops = (OpsService) Proxy.newProxyInstance(OpsService.class.getClassLoader(),
                new Class<?>[]{OpsService.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("session")) throw new AssertionError(method);
                    return null;
                });
        var controller = new OpsAiController(ops, db, null);
        var all = new Rule("ALL", "", false, "CLASSIC");
        var invalid = List.of(new Policy("OFF", null, List.of(all)),
                new Policy("CLASSIC", "ZHIGU", List.of()), new Policy("ZHIGU", "ZHIGU", List.of(all)),
                new Policy("CLASSIC", "CLASSIC", List.of(all, all)),
                new Policy("BOTH", "CLASSIC", List.of(new Rule("USER", "u", true, "CLASSIC"))),
                new Policy("BOTH", "CLASSIC", List.of(new Rule("DEPT", "", false, "BOTH"))));
        for (var policy : invalid) rejected(BusinessException.class, () -> controller.save("e", policy));
        if (db.locks != invalid.size()) throw new AssertionError("Did not reach policy validation");
    }

    public static void main(String[] args) {
        try {
            checkLaunch();
            checkScope();
            checkValidation();
            System.out.println("AiPolicyAccessTest: launch, tenant isolation, ops authorization and rule validation passed");
        } finally {
            LoginUserHolder.clear();
        }
    }
}
