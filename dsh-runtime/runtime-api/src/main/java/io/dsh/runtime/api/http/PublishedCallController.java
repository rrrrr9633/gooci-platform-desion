package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.dispatcher.FunctionDispatcher;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Prod function calls for publish links. Only the DSH service identity ({@code publish:call}, bound to this app) is
 * accepted; developer tokens are rejected so that link switches and rate limits cannot be bypassed.
 */
@RestController
@RequestMapping("/v1/tenants/{tenantId}/apps/{appId}/envs/prod/functions")
@ConditionalOnProperty(name = "dsh.dispatch.enabled", havingValue = "true")
public class PublishedCallController {
    private final FunctionDispatcher dispatcher;
    public PublishedCallController(FunctionDispatcher dispatcher) { this.dispatcher = dispatcher; }

    @PostMapping(path = "/{name}:call", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> call(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId,
                                                    @PathVariable UUID appId, @PathVariable String name, @RequestBody String body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dispatcher.callPublished(actor, tenantId, appId, name, FunctionDispatcher.parseCall(body)));
    }
}
