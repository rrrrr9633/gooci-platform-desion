package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.service.ModuleHandoffService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/module-handoff")
public class ModuleHandoffController {

    private final ModuleHandoffService handoff;

    public ModuleHandoffController(ModuleHandoffService handoff) {
        this.handoff = handoff;
    }

    @PostMapping("/issue")
    public ResponseEntity<ApiResult<ModuleHandoffService.Launch>> issue(@Valid @RequestBody IssueRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok(handoff.issue(request.appCode())));
    }

    public record IssueRequest(@NotBlank @Size(max = 50) String appCode) {
    }
}
