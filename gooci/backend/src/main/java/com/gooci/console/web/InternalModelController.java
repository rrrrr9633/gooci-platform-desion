package com.gooci.console.web;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gooci.console.service.AiModelService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Deployment-only routes. No browser identity, upstream URL or headers are forwarded. */
@RestController
@RequestMapping("/api/cloud-launch")
public class InternalModelController {
    private final AiModelService models;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(12))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    public InternalModelController(AiModelService models) { this.models = models; }

    public record Scope(String deploymentId, String userId, String enterpriseId, String provider, ObjectNode body) {}

    @PostMapping("/models")
    public ResponseEntity<AiModelService.Catalog> catalog(@RequestHeader("X-Gooci-Deployment-Credential") String credential,
                                                         @RequestBody Scope scope) {
        var result = models.catalog(scope.deploymentId(), scope.userId(), credential);
        if (!result.enterpriseId().equals(scope.enterpriseId())) return ResponseEntity.status(403).build();
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(result);
    }

    @PostMapping("/model-chat")
    public void chat(@RequestHeader("X-Gooci-Deployment-Credential") String credential,
                     @RequestBody Scope scope, HttpServletResponse response) throws IOException {
        var request = models.authorize(scope.deploymentId(), scope.userId(), credential,
                scope.enterpriseId(), scope.provider(), scope.body());
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        try {
            var upstream = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var input = upstream.body()) {
                boolean stream = scope.body().path("stream").asBoolean(false);
                String type = stream ? "text/event-stream" : "application/json";
                String contentType = upstream.headers().firstValue("Content-Type").orElse("").split(";")[0].strip();
                if (upstream.statusCode() != 200 || !contentType.equalsIgnoreCase(type)) {
                    response.setStatus(upstream.statusCode() == 429 ? 429 : 502);
                    return;
                }
                response.setContentType(type);
                var out = response.getOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = input.read(buffer)) >= 0;) {
                    out.write(buffer, 0, n);
                    if (stream) out.flush();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            response.setStatus(503);
        } catch (IOException e) {
            if (!response.isCommitted()) { response.resetBuffer(); response.setStatus(502); }
            else response.getOutputStream().close();
        }
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Void> rejected() { return ResponseEntity.status(403).build(); }
}
