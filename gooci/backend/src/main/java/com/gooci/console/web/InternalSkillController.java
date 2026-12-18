package com.gooci.console.web;

import com.gooci.console.common.BusinessException;
import com.gooci.console.service.AiModelService;
import com.gooci.console.service.SkillLibrary;
import com.gooci.console.service.SkillTasks;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

@RestController
public class InternalSkillController {
    private final AiModelService models;
    private final SkillLibrary library;
    private final SkillTasks tasks;
    private final com.gooci.console.service.SkillTurnDispatcher dispatcher;
    private final com.gooci.console.service.SkillExchange exchange;
    private final com.gooci.console.service.ExchangeGuard guard;
    public InternalSkillController(AiModelService models, SkillLibrary library, SkillTasks tasks,
                                   com.gooci.console.service.SkillTurnDispatcher dispatcher,
                                   com.gooci.console.service.SkillExchange exchange,
                                   com.gooci.console.service.ExchangeGuard guard) {
        this.models=models; this.library=library; this.tasks=tasks; this.dispatcher=dispatcher;
        this.exchange=exchange; this.guard=guard;
    }
    public record Request(String deploymentId,String userId,String enterpriseId,String action,
                          SkillLibrary.Draft draft, UUID id, SkillTasks.Selection selection, String sessionId) {}

    @PostMapping(value="/api/cloud-launch/skills/exchange",consumes="application/json")
    public ResponseEntity<?> exchange(@RequestHeader("X-Gooci-Deployment-Credential") String credential,
                                      @RequestHeader("X-Gooci-Skill-Channel") String channel,
                                      jakarta.servlet.http.HttpServletRequest request) throws java.io.IOException {
        int max=com.gooci.console.service.SkillExchange.MAX_REQUEST;
        if(request.getContentLengthLong()>max) return ResponseEntity.status(413).build();
        byte[] bytes=request.getInputStream().readNBytes(max+1);
        if(bytes.length>max) return ResponseEntity.status(413).build();
        return ResponseEntity.ok().header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff")
                .body(exchange.exchange(credential,channel,bytes));
    }

    // Never obtain the session, task or selection from model arguments. Old integrations
    // without a session retain script-only behavior and cannot access exchange data.
    private com.gooci.console.service.ExchangeGuard.Scope bind(String deployment, String tenant, String user,
                                                               String session, SkillTasks.Selection selection,
                                                               SkillTasks.Result resolved) {
        if (session == null || selection.selected().isEmpty()) return null;
        var manual = resolved.materials().stream().map(SkillTasks.Material::revision)
                .filter(selection.selected()::contains).toList();
        return guard.bind(new com.gooci.console.service.ExchangeGuard.Owner(deployment,tenant,user,session),
                selection.task(),manual);
    }

    public record Execution(String deploymentId, String userId, String enterpriseId, String action,
                            SkillTasks.Selection selection, UUID turnId, UUID revision, String input, String sessionId) {}

    @PostMapping("/api/cloud-launch/skill-execution")
    public ResponseEntity<?> execute(@RequestHeader("X-Gooci-Deployment-Credential") String credential,
                                     @RequestBody Execution request) {
        String deployment = request.deploymentId();
        String user = request.userId();
        String tenant = models.catalog(deployment, user, credential).enterpriseId();
        if (SkillLibrary.SYSTEM.equals(tenant) || !tenant.equals(request.enterpriseId()))
            return ResponseEntity.status(403).build();
        Object result = switch (request.action()) {
            case "begin" -> {
                var selection = request.selection();
                var resolved = tasks.resolve(tenant, user, selection);
                var scope = bind(deployment, tenant, user, request.sessionId(), selection, resolved);
                yield dispatcher.register(deployment, tenant, user, selection.selected(), scope);
            }
            case "run" -> Map.of("output", dispatcher.run(deployment, tenant, user, request.sessionId(),
                    request.turnId(), request.revision(), request.input()));
            case "finish", "cancel" -> {
                dispatcher.finish(deployment, tenant, user, request.sessionId(), request.turnId());
                yield true;
            }
            default -> throw new BusinessException("不支持的执行操作");
        };
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(result);
    }

    @PostMapping("/api/cloud-launch/skills")
    public ResponseEntity<?> handle(@RequestHeader("X-Gooci-Deployment-Credential") String credential,
                                    @RequestBody Request request) {
        String user=request.userId();
        var catalog=models.catalog(request.deploymentId(),user,credential);
        String tenant=catalog.enterpriseId();
        if (SkillLibrary.SYSTEM.equals(tenant) || !tenant.equals(request.enterpriseId())) return ResponseEntity.status(403).build();
        Object data=switch(request.action()) {
            case "catalog" -> library.available(tenant,user);
            case "mine" -> Map.of("drafts",library.drafts(tenant,user),"versions",library.versions(tenant,user));
            case "open" -> library.own(tenant,user,request.id());
            case "draft" -> library.draft(tenant,user,request.id());
            case "save" -> library.saveDraft(tenant,user,request.draft());
            case "delete" -> { library.removeDraft(tenant,user,request.id()); yield true; }
            case "submit" -> library.submit(tenant,user,request.draft(),false);
            case "resolve" -> {
                var resolved = tasks.resolve(tenant,user,request.selection());
                bind(request.deploymentId(),tenant,user,request.sessionId(),request.selection(),resolved);
                var executable = dispatcher.begin(tenant,user,request.selection().selected())
                        .map(com.gooci.console.service.SkillTurnDispatcher.Turn::revisions).orElseGet(java.util.Set::of);
                yield Map.of("defaults",resolved.defaults(),"builtins",resolved.builtins(),
                        "materials",resolved.materials(),"executable",executable);
            }
            default -> throw new BusinessException("不支持的操作");
        };
        return ResponseEntity.ok().header("Cache-Control","no-store").body(data);
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> failure(Exception ex) {
        if (ex instanceof BusinessException) return ResponseEntity.badRequest().body(Map.of("message",ex.getMessage()));
        return ResponseEntity.status(403).build();
    }
}
