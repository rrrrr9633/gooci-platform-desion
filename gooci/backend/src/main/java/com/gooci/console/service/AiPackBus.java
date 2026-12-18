package com.gooci.console.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gooci.console.common.AiFamily;
import com.gooci.console.common.BusinessException;
import com.gooci.console.common.YanweiApps;
import com.gooci.console.domain.AppOpen;
import com.gooci.console.domain.SysUser;
import com.gooci.console.mapper.AppOpenMapper;
import com.gooci.console.mapper.SysUserMapper;
import com.gooci.console.security.LoginUserHolder;
import com.gooci.console.web.dto.AiInvokeReq;
import com.gooci.console.web.dto.AiPackView;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * AI 中台的模块总线。只打已开通包登记的 apiOrigin，不扫端口。
 */
@Service
public class AiPackBus {

    public static final String PROTOCOL = "gooci.mod/v1";

    private final SysUserMapper sysUserMapper;
    private final AppOpenMapper appOpenMapper;
    private final ModuleHandoffService handoff;
    private final HubActorGate hubActor;
    private final ObjectMapper mapper;
    private final String yanweiApiOrigin;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public AiPackBus(
            SysUserMapper sysUserMapper,
            AppOpenMapper appOpenMapper,
            ModuleHandoffService handoff,
            HubActorGate hubActor,
            ObjectMapper mapper,
            @Value("${gooci.yanwei-api-url:http://127.0.0.1:20008}") String yanweiApiUrl) {
        this.sysUserMapper = sysUserMapper;
        this.appOpenMapper = appOpenMapper;
        this.handoff = handoff;
        this.hubActor = hubActor;
        this.mapper = mapper;
        this.yanweiApiOrigin = YanweiApps.origin(yanweiApiUrl);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ToolAccess tools;

    // Both AI launchers consume business packs; neither is a pack provider.
    private static boolean isAiEntry(String code) {
        return ToolAccess.ZHIGU_APP.equals(code) || AiFamily.member(code);
    }

    public List<AiPackView> packs() {
        String enterId = requireEnterId();
        var permitted = tools.visible().stream().map(ToolAccess.Tool::id).collect(java.util.stream.Collectors.toSet());
        List<AppOpen> rows = appOpenMapper.selectList(new LambdaQueryWrapper<AppOpen>()
                .eq(AppOpen::getTsEnterId, enterId)
                .orderByAsc(AppOpen::getSortNo));
        List<AiPackView> views = new ArrayList<>();
        for (AppOpen row : rows) {
            if (!permitted.contains(row.getId()) || isAiEntry(row.getAppCode())) continue;
            if ("1".equals(row.getHideFlag())) continue;
            views.add(toView(row));
        }
        return views;
    }

    public JsonNode manifest(String appCode) {
        tools.require(appCode);
        AppOpen row = open(appCode);
        String pack = YanweiApps.packOf(row.getAppCode());
        String path = "/api/mod/manifest" + (pack == null ? "" : "?pack=" + pack);
        return call(row, "GET", path, null, pack == null ? null : handoffTicket(row.getAppCode()));
    }

    public JsonNode invoke(String appCode, AiInvokeReq req) {
        if (req == null || req.getOp() == null || req.getOp().isBlank()) {
            throw new BusinessException("缺少 op");
        }
        tools.require(appCode);
        AppOpen row = open(appCode);
        String pack = YanweiApps.packOf(row.getAppCode());
        if (pack == null || pack.isBlank()) pack = row.getAppCode();
        if (req.getPack() != null && !req.getPack().isBlank() && !pack.equals(req.getPack())) throw ToolAccess.denied();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("pack", pack);
        body.put("op", req.getOp().trim());
        body.put("args", req.getArgs() == null ? Map.of() : req.getArgs());
        return call(row, "POST", "/api/mod/invoke", body, handoffTicket(row.getAppCode()));
    }

    private AiPackView toView(AppOpen row) {
        AiPackView view = new AiPackView();
        view.setAppCode(row.getAppCode());
        view.setAppName(row.getAppName());
        view.setPack(YanweiApps.member(row.getAppCode()) ? YanweiApps.packOf(row.getAppCode()) : row.getAppCode());
        view.setProtocol(PROTOCOL);
        view.setApiOrigin(apiOrigin(row));
        view.setSkill(YanweiApps.member(row.getAppCode()) ? "yanwei-power" : "gooci-mod");
        view.setBound(view.getApiOrigin() != null && !view.getApiOrigin().isBlank());
        return view;
    }

    private String apiOrigin(AppOpen row) {
        if (YanweiApps.member(row.getAppCode())) return yanweiApiOrigin;
        return YanweiApps.origin(row.getTargetUrl());
    }

    private AppOpen open(String appCode) {
        if (appCode == null || appCode.isBlank()) throw new BusinessException("缺少模块编码");
        if (isAiEntry(appCode)) throw new BusinessException("AI 功能走中台门口，不走模块总线");
        String enterId = requireEnterId();
        AppOpen row = appOpenMapper.selectOne(new LambdaQueryWrapper<AppOpen>()
                .eq(AppOpen::getTsEnterId, enterId)
                .eq(AppOpen::getAppCode, appCode.trim()));
        if (row == null) throw new BusinessException("未开通 " + appCode);
        if (apiOrigin(row).isBlank()) throw new BusinessException(appCode + " 还没有模块总线地址");
        return row;
    }

    private String handoffTicket(String appCode) {
        if (!YanweiApps.member(appCode)) return null;
        try {
            String live = handoff.ticket(appCode);
            if (live != null && !live.isBlank()) return live;
        } catch (BusinessException ignored) {
            /* 中台会话没有工作台登录时不拦，改用进中台时记下的人 */
        }
        String planted = hubActor.token();
        return planted == null || planted.isBlank() ? null : planted;
    }

    private JsonNode call(AppOpen row, String method, String path, Map<String, Object> body, String ticket) {
        String origin = apiOrigin(row);
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(origin + path))
                    .timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json");
            if (ticket != null && !ticket.isBlank()) {
                builder.header("X-Yanwei-Handoff", ticket);
            }
            if ("POST".equals(method)) {
                builder.header("Content-Type", "application/json");
                builder.POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8));
            } else {
                builder.GET();
            }
            HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 400) {
                throw new BusinessException(row.getAppCode() + " 模块总线 HTTP " + resp.statusCode());
            }
            JsonNode root = mapper.readTree(resp.body() == null || resp.body().isBlank() ? "{}" : resp.body());
            int code = root.path("code").asInt(0);
            if (code != 0) {
                throw new BusinessException(root.path("message").asText("模块调用失败"));
            }
            return root.get("data");
        } catch (BusinessException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException("模块总线被中断");
        } catch (Exception ex) {
            throw new BusinessException(row.getAppCode() + " 模块总线连不上：" + origin);
        }
    }

    private String requireEnterId() {
        if (LoginUserHolder.ops()) {
            throw new BusinessException("请使用企业账号查看中台");
        }
        String userId = LoginUserHolder.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new BusinessException("未登录");
        }
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || user.getTsEnterId() == null || user.getTsEnterId().isBlank()) {
            throw new BusinessException("未登录");
        }
        return user.getTsEnterId();
    }
}
