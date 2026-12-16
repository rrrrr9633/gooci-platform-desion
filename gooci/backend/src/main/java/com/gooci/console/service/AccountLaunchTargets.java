package com.gooci.console.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gooci.console.common.AiFamily;
import com.gooci.console.common.ExtTargetSupport;
import com.gooci.console.common.YanweiApps;
import com.gooci.console.security.LoginUserHolder;
import java.net.URI;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/** Resolves browser destinations: same-machine loopback first, public HTTPS last. */
@Service
public class AccountLaunchTargets {
    private final Map<String, Map<String, String>> accounts;
    private final ExtTargetSupport.Policy policy;
    private final String yanweiBaseUrl;
    private final String aiHubUrl;

    public AccountLaunchTargets(ObjectMapper mapper, Environment environment,
            @Value("${gooci.ext-allow-hosts:}") String allowHosts,
            @Value("${gooci.yanwei-base-url:}") String yanweiBaseUrl) {
        String configured = environment.getProperty("GOOCI_ACCOUNT_LAUNCH_TARGETS", "{}");
        boolean publicHttpsOnly = environment.getProperty("gooci.ext-public-https-only", Boolean.class, true);
        policy = ExtTargetSupport.policy(allowHosts, publicHttpsOnly);
        this.yanweiBaseUrl = yanweiBaseUrl == null ? "" : yanweiBaseUrl.trim();
        String hub = environment.getProperty("gooci.ai-hub-url");
        if (hub == null || hub.isBlank()) {
            hub = environment.getProperty("GOOCI_AI_HUB_URL", "");
        }
        this.aiHubUrl = hub == null ? "" : hub.trim();
        try {
            accounts = mapper.readValue(configured, new TypeReference<>() {});
            if (accounts == null || accounts.values().stream().anyMatch(routes -> routes == null)) {
                throw new IllegalArgumentException();
            }
        } catch (Exception ex) {
            throw new IllegalArgumentException("GOOCI_ACCOUNT_LAUNCH_TARGETS must map user IDs to module URL maps");
        }
    }

    public String resolve(String appCode, String enterpriseTarget) {
        String userId = LoginUserHolder.getUserId();
        if (userId == null || userId.isBlank() || LoginUserHolder.ops()) return "";
        var routes = accounts.getOrDefault(userId, Map.of());
        String account = routes.get(appCode);
        String yanwei = YanweiApps.member(appCode) ? YanweiApps.href(yanweiBaseUrl, appCode) : "";
        String hub = AiFamily.HUB.equals(appCode) || AiFamily.function(appCode) ? aiHubUrl : "";
        return pick(account, yanwei, hub, enterpriseTarget);
    }

    private String pick(String... candidates) {
        String fallback = "";
        for (String raw : candidates) {
            if (raw == null || raw.isBlank()) continue;
            String target = raw.trim();
            if (!allowed(target)) continue;
            if (loopback(target)) return target;
            if (fallback.isEmpty()) fallback = target;
        }
        return fallback;
    }

    private boolean allowed(String target) {
        return ExtTargetSupport.denyReason(target, policy, true) == null;
    }

    private static boolean loopback(String target) {
        try {
            URI uri = URI.create(target);
            if (uri.getRawUserInfo() != null) return false;
            return ExtTargetSupport.loopbackHost(uri.getHost());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
