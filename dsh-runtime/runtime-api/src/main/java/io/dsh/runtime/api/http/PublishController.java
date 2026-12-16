package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.AppModel.*;
import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.migration.PublishService;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Publishing to prod and rolling back, for the application OWNER. Bodies are parsed strictly. */
@RestController
@RequestMapping("/v1/tenants/{tenantId}/apps/{appId}/envs/prod")
@ConditionalOnProperty(name = "dsh.data.enabled", havingValue = "true")
public class PublishController {
    private final PublishService publishing;
    public PublishController(PublishService publishing) { this.publishing = publishing; }

    @PostMapping(path = "/publish:plan", consumes = MediaType.APPLICATION_JSON_VALUE) @ResponseStatus(HttpStatus.CREATED)
    public PublishPlanView plan(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId, @RequestBody String body) {
        return publishing.planPublish(actor, tenantId, appId, PublishService.parsePublish(body));
    }

    @PostMapping(path = "/rollback:plan", consumes = MediaType.APPLICATION_JSON_VALUE) @ResponseStatus(HttpStatus.CREATED)
    public PublishPlanView rollback(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId, @RequestBody String body) {
        return publishing.planRollback(actor, tenantId, appId, PublishService.parseRollback(body));
    }

    @GetMapping("/publish-plans/{planId}")
    public PublishPlanView getPlan(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId, @PathVariable UUID planId) {
        return publishing.plan(actor, tenantId, appId, planId);
    }

    @PostMapping(path = "/publish:apply", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ReleaseView apply(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId, @RequestBody String body) {
        return publishing.apply(actor, tenantId, appId, PublishService.parseApply(body));
    }

    @GetMapping("/releases")
    public List<ReleaseView> releases(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId) {
        return publishing.releases(actor, tenantId, appId);
    }

    @GetMapping("/release")
    public ReleaseView current(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId) {
        return publishing.current(actor, tenantId, appId);
    }
}
