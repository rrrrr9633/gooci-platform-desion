package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.service.AiHubService;
import com.gooci.console.service.AiPackBus;
import com.gooci.console.web.dto.AiHubView;
import com.gooci.console.web.dto.AiInvokeReq;
import com.gooci.console.web.dto.AiPackView;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @ClassName AiHubController
 * @Description 中台绑定、AI 功能目录、已开通业务包总线。浏览器不拿内部下一跳；总线接口给中台 agent 用

 * @author GooCi
 * @date 2026-03-26
 */
@RestController
@RequestMapping("/api/console/ai")
public class AiHubController {

    private final AiHubService aiHubService;
    private final AiPackBus aiPackBus;

    public AiHubController(AiHubService aiHubService, AiPackBus aiPackBus) {
        this.aiHubService = aiHubService;
        this.aiPackBus = aiPackBus;
    }

    @GetMapping("/hub")
    public ApiResult<AiHubView> hub() {
        return ApiResult.ok(aiHubService.load());
    }

    @PostMapping("/enter")
    public ApiResult<Void> enter() {
        aiHubService.enter();
        return ApiResult.ok(null);
    }

    @GetMapping("/packs")
    public ApiResult<List<AiPackView>> packs() {
        return ApiResult.ok(aiPackBus.packs());
    }

    @GetMapping("/packs/{appCode}/manifest")
    public ApiResult<JsonNode> manifest(@PathVariable String appCode) {
        return ApiResult.ok(aiPackBus.manifest(appCode));
    }

    @PostMapping("/packs/{appCode}/invoke")
    public ApiResult<JsonNode> invoke(@PathVariable String appCode, @RequestBody AiInvokeReq req) {
        return ApiResult.ok(aiPackBus.invoke(appCode, req));
    }
}
