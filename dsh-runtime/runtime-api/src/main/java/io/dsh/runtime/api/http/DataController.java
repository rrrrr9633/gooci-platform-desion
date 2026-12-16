package io.dsh.runtime.api.http;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.migration.DataResourceService;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/tenants/{tenantId}")
@ConditionalOnProperty(name="dsh.data.enabled",havingValue="true")
public class DataController {
    private final DataResourceService data;
    public DataController(DataResourceService data){this.data=data;}
    @PostMapping("/datasources") @ResponseStatus(HttpStatus.CREATED)
    public SourceView register(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,
                               @RequestBody DataResourceService.RegisterSource body){return data.register(actor,tenantId,body);}
    @GetMapping("/datasources")
    public List<SourceView> sources(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId){return data.sources(actor,tenantId);}
    @PostMapping("/datasources/{id}/test")
    public Map<String,Object> test(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID id){return data.test(actor,tenantId,id);}
    @PatchMapping("/datasources/{id}")
    public SourceView active(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID id,@RequestBody Active body){
        if(body.active()==null)throw new PlatformException(ErrorCode.VALIDATION_ERROR,"Active required");
        return data.setActive(actor,tenantId,id,body.active());
    }
    @PutMapping("/datasources/{id}/credential") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void rotate(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID id,@RequestBody Credential body){
        data.rotateCredential(actor,tenantId,id,body.password());
    }
    @PostMapping("/apps/{appId}/bindings")
    public BindingView bind(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId,@RequestBody Binding body){
        return data.bind(actor,tenantId,appId,body.datasourceId(),body.environment());
    }
    @GetMapping("/apps/{appId}/bindings")
    public List<BindingView> bindings(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId){
        return data.bindings(actor,tenantId,appId);
    }
    @PostMapping("/apps/{appId}/bindings/{bindingId}/resources") @ResponseStatus(HttpStatus.CREATED)
    public ResourceView resource(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId,
                                 @PathVariable UUID bindingId,@RequestBody Definition body){return data.createResource(actor,tenantId,appId,bindingId,body);}
    @GetMapping("/apps/{appId}/bindings/{bindingId}/resources")
    public List<ResourceView> resources(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId,
                                       @PathVariable UUID bindingId){return data.resources(actor,tenantId,appId,bindingId);}
    @PostMapping("/apps/{appId}/bindings/{bindingId}/data/{entity}/query")
    public Object query(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId,
                        @PathVariable UUID bindingId,@PathVariable String entity,@RequestBody Query body){
        // withTotal returns {rows, total}; otherwise the row array.
        return data.execute(actor,tenantId,appId,bindingId,false,s->body!=null&&Boolean.TRUE.equals(body.withTotal())?s.page(entity,body):s.select(entity,body));
    }
    @GetMapping("/apps/{appId}/bindings/{bindingId}/data/{entity}/{id}")
    public Map<String,Object> get(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId,
                                 @PathVariable UUID bindingId,@PathVariable String entity,@PathVariable UUID id){
        var result=data.execute(actor,tenantId,appId,bindingId,false,s->s.get(entity,id));
        if(result==null)throw new PlatformException(ErrorCode.NOT_FOUND,"Row not found");
        return result;
    }
    @PostMapping("/apps/{appId}/bindings/{bindingId}/data/{entity}") @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> insert(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId,
                                    @PathVariable UUID bindingId,@PathVariable String entity,@RequestBody Map<String,Object> body){
        return data.execute(actor,tenantId,appId,bindingId,true,s->s.insert(entity,body));
    }
    @PatchMapping("/apps/{appId}/bindings/{bindingId}/data/{entity}")
    public Map<String,Integer> update(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId,
                                     @PathVariable UUID bindingId,@PathVariable String entity,@RequestBody Mutation body){
        return data.execute(actor,tenantId,appId,bindingId,true,s->Map.of("affected",s.update(entity,body.values(),body.where())));
    }
    @PostMapping("/apps/{appId}/bindings/{bindingId}/data/{entity}/delete")
    public Map<String,Integer> delete(@AuthenticationPrincipal RequestActor actor,@PathVariable UUID tenantId,@PathVariable UUID appId,
                                     @PathVariable UUID bindingId,@PathVariable String entity,@RequestBody Query body){
        return data.execute(actor,tenantId,appId,bindingId,true,s->Map.of("affected",s.delete(entity,body.where())));
    }
    public record Active(Boolean active){}
    public record Binding(UUID datasourceId,Environment environment){}
    public record Credential(String password){@Override public String toString(){return "Credential[redacted]";}}
}
