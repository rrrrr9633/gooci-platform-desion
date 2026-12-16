package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.service.CustomRequestService;
import com.gooci.console.web.dto.CreateCustomRequestCommand;
import com.gooci.console.web.dto.CustomRequestRowView;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @ClassName CustomRequestController
 * @Description 企业工作台提出定制需求。运营台不能代提
 * @author GooCi
 * @date 2026-12-13
 */
@RestController
@RequestMapping("/api/console/custom-requests")
public class CustomRequestController {

    private final CustomRequestService customRequestService;

    public CustomRequestController(CustomRequestService customRequestService) {
        this.customRequestService = customRequestService;
    }

    @GetMapping
    public ApiResult<List<CustomRequestRowView>> list() {
        return ApiResult.ok(customRequestService.listMine());
    }

    @PostMapping
    public ApiResult<List<CustomRequestRowView>> submit(@Valid @RequestBody CreateCustomRequestCommand command) {
        return ApiResult.ok(customRequestService.submit(command));
    }
}
