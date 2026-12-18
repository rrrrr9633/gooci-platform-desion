package com.yanwei.platform.web;

import com.yanwei.platform.common.ApiResult;
import com.yanwei.platform.service.NavService;
import com.yanwei.platform.web.dto.NavTreeView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * @ClassName NavController
 * @Description 左侧模块分布。entry 对应工作台：draw 图文档管理、order 订单管理、qc 质量检验、report 报告生成器
 */
@RestController
@RequestMapping("/api/nav")
public class NavController {

    private final NavService navService;

    public NavController(NavService navService) {
        this.navService = navService;
    }

    @GetMapping
    public ApiResult<NavTreeView> tree(@RequestParam(required = false) String entry) {
        return ApiResult.ok(navService.loadTree(entry));
    }
}
