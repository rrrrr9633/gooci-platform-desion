package com.gooci.console.service;

import com.gooci.console.common.AiFamily;
import com.gooci.console.common.BusinessException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.*;

/** The verified employee's enterprise determines both the catalog and the upstream credential. */
@Service
public class AiModelService {
    private static final String OFFICIAL = "deepseek-official/";
    private static final List<String> ROUTES = List.of(
            OFFICIAL + "deepseek-flash", OFFICIAL + "deepseek-v4-flash", OFFICIAL + "deepseek-v4-pro",
            OFFICIAL + "deepseek-v4-flash-vision-exp",
            "custom/gemini-3.8-flash-high", "custom/grok-4.7", "custom/claude-opus-5-5",
            "custom/claude-fable-5-1", "custom/gemini-4-hydrogen", "custom/gemini-4-neon", "custom/gpt-6.3-astra");
    private final JdbcTemplate db;
    private final CloudLaunchService launches;
    private final ToolAccess tools;
    private final AiProviderVault vault;

    public AiModelService(JdbcTemplate db, CloudLaunchService launches, ToolAccess tools, AiProviderVault vault) {
        this.db = db;
        this.launches = launches;
        this.tools = tools;
        this.vault = vault;
    }

    public record Option(String route, boolean configured) {}
    public record Grant(List<String> routes, String defaultRoute) {}
    public record Editor(List<Option> options, Grant grant) {}
    public record Catalog(String enterpriseId, List<String> routes) {}

    private Set<String> configured(String enterprise) {
        var active = new HashSet<String>();
        for (var s : vault.statuses(enterprise)) if (s.enabled() && s.configured()) active.add(s.provider());
        var routes = new HashSet<String>();
        for (String route : ROUTES) if (active.contains(route.split("/")[0])) routes.add(route);
        return routes;
    }

    private Grant read(String enterprise) {
        var rows = db.query("""
                SELECT model_route,is_default FROM gooci_console.tr_ai_model_grant
                WHERE ts_enter_id=? ORDER BY is_default DESC,model_route
                """, (rs, n) -> Map.entry(rs.getString(1), rs.getBoolean(2)), enterprise);
        return new Grant(rows.stream().map(Map.Entry::getKey).filter(ROUTES::contains).toList(),
                rows.stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).filter(ROUTES::contains).findFirst().orElse(null));
    }

    public Editor editor(String enterprise) {
        var active = configured(enterprise);
        return new Editor(ROUTES.stream().map(r -> new Option(r, active.contains(r))).toList(), read(enterprise));
    }

    @Transactional
    public Editor save(String enterprise, Grant grant) {
        if (grant == null || grant.routes() == null || grant.routes().size() > ROUTES.size()
                || grant.routes().stream().anyMatch(r -> r == null || !ROUTES.contains(r))
                || new HashSet<>(grant.routes()).size() != grant.routes().size()
                || (grant.routes().isEmpty() ? grant.defaultRoute() != null : grant.defaultRoute() == null
                        || !grant.routes().contains(grant.defaultRoute()))) {
            throw new BusinessException("请选择有效的模型和默认模型");
        }
        db.update("DELETE FROM gooci_console.tr_ai_model_grant WHERE ts_enter_id=?", enterprise);
        for (String route : grant.routes()) {
            db.update("INSERT INTO gooci_console.tr_ai_model_grant(ts_enter_id,model_route,is_default) VALUES(?,?,?)",
                    enterprise, route, route.equals(grant.defaultRoute()));
        }
        return editor(enterprise);
    }

    @Transactional(readOnly = true)
    public Catalog catalog(String deployment, String user, String credential) {
        var access = launches.snapshot(deployment, credential, user);
        if (!access.modules().contains(AiFamily.HUB) || !user.equals(access.userId())) throw denied();
        String enterprise = tools.actor(user, false).enterprise();
        if (enterprise == null || enterprise.isBlank()) throw denied();
        var active = configured(enterprise);
        // read() sorts the default first, including after filtering unavailable providers.
        return new Catalog(enterprise, read(enterprise).routes().stream().filter(active::contains).toList());
    }

    @Transactional(readOnly = true)
    public HttpRequest authorize(String deployment, String user, String credential, String expectedEnterprise,
                                 String provider, ObjectNode body) {
        var catalog = catalog(deployment, user, credential);
        String model = body.path("model").textValue();
        if (model == null || !catalog.enterpriseId().equals(expectedEnterprise)
                || !catalog.routes().contains(provider + "/" + model)) throw denied();
        String key = vault.activeKey(catalog.enterpriseId(), provider);
        if (key.isEmpty()) throw denied();
        var uri = URI.create(provider.equals("deepseek-official") ? "https://api.deepseek.com/chat/completions"
                : "https://new.zhushouzl.cloud/v1/chat/completions");
        return HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
    }

    private static ResponseStatusException denied() { return new ResponseStatusException(HttpStatus.FORBIDDEN); }
}
