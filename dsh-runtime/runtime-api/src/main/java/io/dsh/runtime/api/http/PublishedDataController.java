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

/** Prod page queries ({@code app.query}) for publish links, as the DSH service; always under the published pageRead. */
@RestController
@RequestMapping("/v1/tenants/{tenantId}/apps/{appId}/envs/prod/data")
@ConditionalOnProperty(name = "dsh.data.enabled", havingValue = "true")
public class PublishedDataController {
    private final DevDataService appData;
    public PublishedDataController(DevDataService appData) { this.appData = appData; }

    @PostMapping(path = "/{entity}:query", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> query(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId,
                                                     @PathVariable UUID appId, @PathVariable String entity, @RequestBody String body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(appData.publishedQuery(actor, tenantId, appId, entity, DevDataService.parsePublishedQuery(body)));
    }
}
