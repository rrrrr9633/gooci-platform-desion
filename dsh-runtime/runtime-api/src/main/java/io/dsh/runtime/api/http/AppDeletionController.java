package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.migration.AppDeletionService;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/tenants/{tenantId}/apps/{appId}")
@ConditionalOnProperty(name="dsh.data.enabled", havingValue="true")
public class AppDeletionController {
    private final AppDeletionService deletion;
    public AppDeletionController(AppDeletionService deletion) { this.deletion = deletion; }

    @GetMapping("/deletion-artifacts")
    public AppDeletionService.Artifacts artifacts(@AuthenticationPrincipal RequestActor actor,
            @PathVariable UUID tenantId, @PathVariable UUID appId) { return deletion.artifacts(actor, tenantId, appId); }

    @DeleteMapping @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId) {
        deletion.delete(actor, tenantId, appId);
    }
}
