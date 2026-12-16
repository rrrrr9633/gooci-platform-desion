package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.service.HubNoticeService;
import com.gooci.console.web.dto.HubInboxReq;
import com.gooci.console.web.dto.HubNoticeView;
import com.gooci.console.web.dto.HubTodoDoneReq;
import com.gooci.console.web.dto.HubTodoReq;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 已开通子系统上报待办 / 站内信。人用页仍走 GET /api/console/todo 与 /inbox。
 */
@RestController
@RequestMapping("/api/hub/notice")
public class HubNoticeController {

    private final HubNoticeService notices;

    public HubNoticeController(HubNoticeService notices) {
        this.notices = notices;
    }

    @PostMapping("/todo")
    public ResponseEntity<ApiResult<HubNoticeView>> todo(
            @RequestHeader(name = HubNoticeService.HEADER, required = false) String secret,
            @Valid @RequestBody HubTodoReq req) {
        notices.requireSecret(secret);
        return ok(notices.upsertTodo(req));
    }

    @PostMapping("/todo/done")
    public ResponseEntity<ApiResult<HubNoticeView>> done(
            @RequestHeader(name = HubNoticeService.HEADER, required = false) String secret,
            @Valid @RequestBody HubTodoDoneReq req) {
        notices.requireSecret(secret);
        return ok(notices.done(req));
    }

    @PostMapping("/inbox")
    public ResponseEntity<ApiResult<HubNoticeView>> inbox(
            @RequestHeader(name = HubNoticeService.HEADER, required = false) String secret,
            @Valid @RequestBody HubInboxReq req) {
        notices.requireSecret(secret);
        return ok(notices.writeInbox(req));
    }

    private ResponseEntity<ApiResult<HubNoticeView>> ok(HubNoticeView view) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(view));
    }
}
