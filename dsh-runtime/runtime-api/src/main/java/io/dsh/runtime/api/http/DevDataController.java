package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.migration.DevDataService;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Dev data as a test user: page queries ({@code app.query} in the DSH preview), developer inspection and persistent
 * seed rows. Bodies are parsed strictly so a misspelled query key is reported instead of widening the result.
 */
@RestController
@RequestMapping("/v1/tenants/{tenantId}/apps/{appId}/envs/dev")
@ConditionalOnProperty(name = "dsh.data.enabled", havingValue = "true")
public class DevDataController {
    private final DevDataService devData;
    public DevDataController(DevDataService devData) { this.devData = devData; }

    @PostMapping(path = "/data/{entity}:query", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> query(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId,
                                                     @PathVariable UUID appId, @PathVariable String entity, @RequestBody String body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(devData.query(actor, tenantId, appId, entity, DevDataService.parseQuery(body)));
    }

    @PostMapping(path = "/data:seed", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> seed(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId,
                                                    @PathVariable UUID appId, @RequestBody String body) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(devData.seed(actor, tenantId, appId, DevDataService.parseSeed(body)));
    }
}
