package com.gooci.console.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gooci.console.common.BusinessException;
import com.gooci.console.common.YanweiApps;
import com.gooci.console.domain.SysUser;
import com.gooci.console.domain.AppOpen;
import com.gooci.console.domain.UserAppGrant;
import com.gooci.console.mapper.AppOpenMapper;
import com.gooci.console.mapper.UserAppGrantMapper;
import com.gooci.console.mapper.SysUserMapper;
import com.gooci.console.security.LoginUserHolder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 工作台砖块跳延伟：签发短票。延伟核票后当操作人，不在延伟建登录号。
 */
@Service
public class ModuleHandoffService {

    private final SysUserMapper sysUserMapper;
    private final ObjectMapper mapper;
    private final String origin;
    private final String secret;
    private final AppOpenMapper appOpenMapper;
    private final UserAppGrantMapper grantMapper;

    public ModuleHandoffService(
            SysUserMapper sysUserMapper,
            ObjectMapper mapper,
            AppOpenMapper appOpenMapper,
            UserAppGrantMapper grantMapper,
            @Value("${gooci.yanwei-base-url:}") String origin,
            @Value("${gooci.yanwei-launch-secret:}") String secret) {
        this.sysUserMapper = sysUserMapper;
        this.mapper = mapper;
        this.appOpenMapper = appOpenMapper;
        this.grantMapper = grantMapper;
        this.origin = YanweiApps.origin(origin);
        this.secret = secret == null ? "" : secret.trim();
    }

    public record Launch(String href, String entry) {
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ToolAccess tools;

    public Launch issue(String appCode) {
        tools.require(appCode);
        String entry = YanweiApps.entryOf(appCode);
        if (entry == null) throw new BusinessException("不是延伟入口");
        if (origin.isBlank()) throw new BusinessException("未配置延伟地址");
        String ticket = ticket(appCode);
        if (ticket.isBlank()) throw new BusinessException("模块交接不可用");
        return new Launch(origin + "/?entry=" + entry + "&handoff=" + ticket, entry);
    }

    public String ticket(String appCode) {
        if (LoginUserHolder.ops()) return "";
        String userId = LoginUserHolder.getUserId();
        if (userId == null || userId.isBlank()) return "";
        return ticketForUser(userId, appCode);
    }

    /** 企业账号点进中台时记下这个人。AI_HUB 没有延伟页码，entry 记 hub。 */
    public String ticketForUser(String userId, String appCode) {
        if (secret.isBlank() || userId == null || userId.isBlank()) return "";
        String code = appCode == null ? "" : appCode.trim();
        String entry = YanweiApps.entryOf(code);
        if (entry == null) entry = "hub";
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null) return "";
        var actor = tools.actor(userId,false);
        if (!actor.enterprise().equals(user.getTsEnterId()) || tools.tools(actor).stream()
                .noneMatch(t -> code.equals(t.appCode()) && t.usable(actor))) {
            throw new BusinessException("当前账号没有该模块的访问权限");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uid", user.getId());
        payload.put("name", nz(user.getDisplayName(), "未命名"));
        payload.put("mobile", nz(user.getMobile(), ""));
        payload.put("title", first(user.getJobName(), user.getRoleName(), "员工"));
        payload.put("enterId", nz(user.getTsEnterId(), ""));
        payload.put("app", code.isBlank() ? "AI_HUB" : code);
        payload.put("entry", entry);
        payload.put("exp", Instant.now().getEpochSecond() + 12 * 3600);
        return sign(payload);
    }

    private String sign(Map<String, Object> payload) {
        try {
            return signedBytes(mapper.writeValueAsBytes(payload),secret.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new BusinessException("签发跳转票失败");
        }
    }

    static String signedBytes(byte[] payload, byte[] domainKey) {
        try {
            String body = Base64.getUrlEncoder().withoutPadding().encodeToString(payload);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(domainKey, "HmacSHA256"));
            String sig = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(body.getBytes(StandardCharsets.US_ASCII)));
            return body + "." + sig;
        } catch (Exception e) {
            throw new BusinessException("签发跳转票失败");
        }
    }

    private String first(String a, String b, String fallback) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return fallback;
    }

    private String nz(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s.trim();
    }
}
