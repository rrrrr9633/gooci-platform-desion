package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.AppModel.*;
import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.control.AppRevisionService;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Application revisions. The body is parsed strictly by the runtime so that unknown app.json fields are reported. */
@RestController
@RequestMapping("/v1/tenants/{tenantId}/apps/{appId}/envs")
public class AppController {
    private final AppRevisionService revisions;
    public AppController(AppRevisionService revisions) { this.revisions = revisions; }

    @PostMapping(path = "/dev/revisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<RevisionView> saveDev(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId,
                                                @PathVariable UUID appId, @RequestBody String body) {
        var view = revisions.saveDev(actor, tenantId, appId, AppRevisionService.parse(body));
        return ResponseEntity.status(view.reused() ? HttpStatus.OK : HttpStatus.CREATED).body(view);
    }

    @GetMapping("/{environment}/revision")
    public RevisionView current(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId,
                                @PathVariable String environment) {
        return revisions.current(actor, tenantId, appId, environment);
    }
}
