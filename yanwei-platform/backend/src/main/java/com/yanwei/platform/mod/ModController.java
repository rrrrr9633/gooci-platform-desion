package com.yanwei.platform.mod;

import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模块总线门口。AI 中台和以后每个包都走这两条，不直打业务路径。
 */
@RestController
@RequestMapping("/api/mod")
public class ModController {

    private final ModService modService;

    public ModController(ModService modService) {
        this.modService = modService;
    }

    @GetMapping("/manifest")
    public ApiResult<ModManifestView> manifest(@RequestParam(required = false) String pack) {
        return ApiResult.ok(modService.manifest(pack));
    }

    @PostMapping("/invoke")
    public ApiResult<ModInvokeView> invoke(@RequestBody ModInvokeReq req) {
        return ApiResult.ok(modService.invoke(req));
    }
}
