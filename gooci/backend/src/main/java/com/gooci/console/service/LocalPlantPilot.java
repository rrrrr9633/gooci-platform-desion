package com.gooci.console.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gooci.console.common.ApiResult;
import com.gooci.console.security.LoginUserHolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Only the local host receives the five-minute, deployment-authenticated resource grant. */
@RestController
@RequestMapping("/api/cloud-launch")
public class LocalPlantPilot {
    private final CloudLaunchService launches;
    private final LocalPilotPolicy policy;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private static final URI GATEWAY = URI.create("http://127.0.0.1:20009/gooci/local-pilot");
    private static final String ID = "[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}";

    @org.springframework.beans.factory.annotation.Autowired
    public LocalPlantPilot(CloudLaunchService launches, LocalPilotPolicy policy, ObjectMapper mapper) {
        this(launches, policy, mapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY).build());
    }

    LocalPlantPilot(CloudLaunchService launches, LocalPilotPolicy policy, ObjectMapper mapper, HttpClient client) {
        this.launches = launches;
        this.policy = policy;
        this.mapper = mapper;
        this.client = client;
    }

    public record Request(String appCode, String projectId) {}
    public record Exchange(String deploymentId, String projectId, String ticket, String lease) {}
    public record Grant(String deploymentId, String enterpriseId, String userId, String projectId,
                        String authorId, String appCode, String lease) {}
    private record Ticket(String user, String owner, long deadline, boolean resource) {
        boolean expired() { return deadline - System.nanoTime() <= 0; }
    }
    private static ResponseStatusException deny() { return new ResponseStatusException(HttpStatus.FORBIDDEN); }

    // Keep pilot failures distinct from successful launches even with the workbench's HTTP 200 fallback.
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResult<Void>> pilotFailure(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(ApiResult.fail(failure.getStatusCode().value() == 403 ? "无权访问此试点" : "试点服务暂不可用"));
    }

    @PostMapping("/pilot")
    public ResponseEntity<ApiResult<String>> invoke(@RequestBody Request request) {
        String user = LoginUserHolder.getUserId();
        if (!policy.project.equals(request.projectId()) || !policy.app.equals(request.appCode())
                || LoginUserHolder.ops() || user == null || user.isBlank()) throw deny();
        String owner = policy.owner(user);
        if (owner == null) throw deny();
        tickets.values().removeIf(Ticket::expired);
        if (tickets.size() >= 64) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        String code = UUID.randomUUID().toString();
        tickets.put(code, new Ticket(user, owner, System.nanoTime() + Duration.ofSeconds(8).toNanos(), false));
        try {
            var call = HttpRequest.newBuilder(GATEWAY).timeout(Duration.ofSeconds(12))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of("ticket", code)))).build();
            var response = client.send(call, HttpResponse.BodyHandlers.ofString());
            String url = response.body();
            if (response.statusCode() != 200 || tickets.containsKey(code) || url == null || url.length() > 160
                    || !url.matches("http://" + ID + "\\.localhost:[1-9][0-9]{4}/#" + ID)
                    || URI.create(url).getPort() < 49152 || URI.create(url).getPort() > 65535) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(url));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        } catch (java.io.IOException e) {
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT);
        } finally {
            tickets.remove(code);
        }
    }

    /** Resource requests recheck both the deployment identity and current workbench rights. */
    @PostMapping(value = "/access", params = "scope=plant-runtime")
    public ResponseEntity<ApiResult<Grant>> exchange(@RequestBody Exchange request,
            @RequestHeader("X-Gooci-Deployment-Credential") String credential) {
        if (!policy.deployment.equals(request.deploymentId()) || !policy.project.equals(request.projectId())
                || (request.ticket() == null) == (request.lease() == null)) throw deny();
        boolean resource = request.lease() != null;
        String key = resource ? request.lease() : request.ticket();
        Ticket ticket = tickets.get(key);
        if (ticket == null || ticket.resource() != resource || ticket.expired()) throw deny();
        String enterprise = launches.publicationEnterprise(policy.deployment, credential, ticket.user());
        if (!policy.enterprise.equals(enterprise) || !ticket.owner().equals(policy.owner(ticket.user()))
                || ticket.expired()) throw deny();
        if (!resource) {
            if (!tickets.remove(key, ticket)) throw deny();
            key = UUID.randomUUID().toString();
            tickets.put(key, new Ticket(ticket.user(), ticket.owner(), System.nanoTime() + Duration.ofMinutes(5).toNanos(), true));
        }
        var grant = new Grant(policy.deployment, enterprise, ticket.user(), policy.project, ticket.owner(), policy.app, key);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(grant));
    }
}
