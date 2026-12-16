package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.dispatcher.FunctionDispatcher;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Development runs of registered functions. A completed run returns 200 with
 * {@code status: SUCCEEDED|FAILED} and diagnostics; authorization and limits use HTTP errors.
 */
@RestController
@RequestMapping("/v1/tenants/{tenantId}/apps/{appId}/envs/dev/functions")
@ConditionalOnProperty(name = "dsh.dispatch.enabled", havingValue = "true")
public class FunctionRunController {
    private final FunctionDispatcher dispatcher;
    public FunctionRunController(FunctionDispatcher dispatcher) { this.dispatcher = dispatcher; }

    @PostMapping("/{name}:run")
    public ResponseEntity<Map<String, Object>> run(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId,
                                                   @PathVariable UUID appId, @PathVariable String name, @RequestBody String body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatcher.runDev(actor, tenantId, appId, name, FunctionDispatcher.parse(body)));
    }
}
