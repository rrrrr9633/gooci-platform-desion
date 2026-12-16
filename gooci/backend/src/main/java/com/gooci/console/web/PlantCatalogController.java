package com.gooci.console.web;

import com.gooci.console.common.ApiResult;
import com.gooci.console.service.PlantCatalog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/cloud-launch")
public class PlantCatalogController {
    private final PlantCatalog catalog;

    public PlantCatalogController(PlantCatalog catalog) {
        this.catalog = catalog;
    }

    public record Request(@NotBlank @Size(max=36) String deploymentId, @NotBlank @Size(max=128) String userId,
            @NotBlank String appCode, @NotBlank String targetUrl, String appName, String entryPath,
            @NotBlank @Size(max=36) String projectId) {}

    @PostMapping(value = "/access", params = "scope=plant-projects")
    public ResponseEntity<ApiResult<PlantCatalog.Registry>> projects(@RequestBody PlantCatalog.Cleanup request,
            @RequestHeader(name = "X-Gooci-Deployment-Credential", required = false) String credential) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResult.ok(catalog.projects(request, credential)));
    }

    /** Only the deployment-authenticated access channel can request a fresh project decision. */
    @PostMapping(value = "/access", params = "scope=plant-cleanup")
    public ResponseEntity<?> cleanup(@RequestBody PlantCatalog.Cleanup request,
            @RequestHeader(name = "X-Gooci-Deployment-Credential", required = false) String credential) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(ApiResult.ok(catalog.authorizeCleanup(request, credential)));
        } catch (com.gooci.console.service.CloudLaunchService.PublicationDenied denied) {
            return failure(403, denied.reason.name());
        } catch (org.springframework.web.server.ResponseStatusException error) {
            if (error.getStatusCode().value() == 400) return failure(400, "INVALID_REQUEST");
            return failure(503, "UNAVAILABLE");
        } catch (RuntimeException error) {
            return failure(503, "UNAVAILABLE");
        }
    }

    /** No user, enterprise, publication details or exception text on a failed decision. */
    private static ResponseEntity<?> failure(int status, String reason) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(java.util.Map.of("scope", "plant-cleanup", "reason", reason));
    }

    @PostMapping("/implant")
    public ResponseEntity<ApiResult<PlantCatalog.Receipt>> implant(@Valid @RequestBody Request request,
            @RequestHeader(name="X-Gooci-Deployment-Credential", required=false) String credential) {
        return change(request, credential, false);
    }

    @PostMapping("/offline")
    public ResponseEntity<ApiResult<PlantCatalog.Receipt>> offline(@Valid @RequestBody Request request,
            @RequestHeader(name="X-Gooci-Deployment-Credential", required=false) String credential) {
        return change(request, credential, true);
    }

    private ResponseEntity<ApiResult<PlantCatalog.Receipt>> change(Request request, String credential, boolean offline) {
        var result = catalog.change(request.deploymentId(), credential, request.userId(), request.appCode(),
                request.targetUrl(), request.appName(), request.entryPath(), offline, request.projectId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(result));
    }
}
