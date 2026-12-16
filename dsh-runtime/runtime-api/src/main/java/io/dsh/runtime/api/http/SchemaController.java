package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.DataModel.Environment;
import io.dsh.runtime.contract.RequestActor;
import io.dsh.runtime.contract.SchemaModel.*;
import io.dsh.runtime.migration.SchemaService;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Table structure migrations, schema export and generated TypeScript declarations. */
@RestController
@RequestMapping("/v1/tenants/{tenantId}/apps/{appId}/envs/{environment}")
@ConditionalOnProperty(name = "dsh.data.enabled", havingValue = "true")
public class SchemaController {
    private final SchemaService schemas;
    public SchemaController(SchemaService schemas) { this.schemas = schemas; }

    @PostMapping(path = "/schema:plan", consumes = MediaType.APPLICATION_JSON_VALUE) @ResponseStatus(HttpStatus.CREATED)
    public Plan plan(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId,
                     @PathVariable Environment environment, @RequestBody String body) {
        return schemas.plan(actor, tenantId, appId, environment, SchemaService.parse(body));
    }

    @GetMapping("/schema-plans/{planId}")
    public Plan getPlan(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId,
                        @PathVariable Environment environment, @PathVariable UUID planId) {
        return schemas.getPlan(actor, tenantId, appId, planId);
    }

    @PostMapping("/schema:apply")
    public Applied apply(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId,
                         @PathVariable Environment environment, @RequestBody ApplyRequest body) {
        return schemas.apply(actor, tenantId, appId, body);
    }

    @GetMapping("/schema")
    public SchemaView export(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId,
                             @PathVariable Environment environment) {
        return schemas.export(actor, tenantId, appId, environment);
    }

    @GetMapping(path = "/schema/types.d.ts", produces = "text/plain;charset=UTF-8")
    public ResponseEntity<String> types(@AuthenticationPrincipal RequestActor actor, @PathVariable UUID tenantId, @PathVariable UUID appId,
                                        @PathVariable Environment environment) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType("text/plain;charset=UTF-8"))
                .body(schemas.types(actor, tenantId, appId, environment));
    }
}
