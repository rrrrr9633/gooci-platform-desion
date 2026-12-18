package com.gooci.console.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.gooci.console.common.BusinessException;
import com.gooci.console.service.ExchangeGuard.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static com.gooci.console.service.ExchangeCodec.*;
import static com.gooci.console.service.SkillLibrary.require;

@Service
public class SkillExchange {
    public static final int MAX_REQUEST=REQUEST;
    private static final Set<String> USER=Set.of("attach","artifacts","preview","download","pending","confirm","cancel","finish");
    private static final Set<String> MODEL=Set.of("inputs","publish","query","propose");
    private final ExchangeGuard guard;
    private final ExchangeFiles files;
    private final ExchangeBusiness business;
    private final ExchangeProposals proposals;
    private final AiModelService models;
    private final TransactionTemplate tx;

    public SkillExchange(ExchangeGuard guard,ExchangeFiles files,ExchangeBusiness business,ExchangeProposals proposals,
                         AiModelService models,PlatformTransactionManager manager) {
        this.guard=guard; this.files=files; this.business=business; this.proposals=proposals; this.models=models;
        this.tx=new TransactionTemplate(manager);
    }

    // Gateway must derive this header from separate server-side routes, not from tool JSON.
    public Object exchange(String credential,String channel,byte[] request) {
        require(request.length<=REQUEST,"请求过大");
        JsonNode r=parse(utf8(request));
        fields(r,"deploymentId","enterpriseId","userId","sessionId","taskId","versionId","action","payload");
        String deployment=text(r,"deploymentId"), user=text(r,"userId");
        String tenant=models.catalog(deployment,user,credential).enterpriseId();
        require(text(r,"enterpriseId").equals(tenant),"企业身份不符");
        var owner=new Owner(deployment,tenant,user,text(r,"sessionId"));
        String action=text(r,"action");
        boolean active=MODEL.contains(action)||action.equals("attach");
        Scope s=new Scope(owner,active||action.equals("finish")?uuid(text(r,"taskId")):null,
                active?uuid(text(r,"versionId")):null);
        var payload=r.has("payload")?r.get("payload"):JsonNodeFactory.instance.objectNode();
        try {
            require((channel.equals("user") && USER.contains(action)) || (channel.equals("model") && MODEL.contains(action)),
                    "通道或操作无效");
            // Even if a caller supplies an ambient transaction, a dispatch must never run before commit.
            require(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive(),"交换事务边界无效");
            Object prepared=tx.execute(status->{
                if(action.equals("finish")) {
                    fields(payload); guard.finish(s); return Map.of("finished",true);
                }
                ToolAccess.Actor actor=guard.member(owner,true);
                if(!active) return history(owner,actor,action,payload);
                guard.active(s,true);
                var result=perform(s,actor,action,payload);
                guard.active(s,false);
                guard.member(owner,false);
                return result;
            });
            if(!(prepared instanceof ExchangeProposals.Dispatch dispatch)) return prepared;
            boolean write=action.equals("confirm");
            try {
                require(tenant.equals(models.catalog(deployment,user,credential).enterpriseId()),"企业身份已变化");
                return tx.execute(status->proposals.dispatch(dispatch,write));
            } catch(RuntimeException failed) {
                tx.executeWithoutResult(t->guard.audit(dispatch.scope(),channel,write?"app.unknown":"app.failed",
                        dispatch.id(),write?RegisteredActions.WRITE:RegisteredActions.READ,"denied"));
                if(write) return Map.of("id",dispatch.id(),"state","unknown");
                throw new BusinessException("应用查询未完成");
            }
        } catch(RuntimeException failure) {
            // Separate transaction after rollback. Do not record untrusted strings or payloads.
            String label=USER.contains(action)||MODEL.contains(action)?action:"unknown";
            tx.executeWithoutResult(t->guard.audit(s,Set.of("user","model").contains(channel)?channel:"invalid",label,null,null,"denied"));
            throw failure;
        }
    }

    private Object history(Owner o,ToolAccess.Actor actor,String action,JsonNode p) {
        if(action.equals("artifacts")||action.equals("pending")) {
            fields(p);
            guard.audit(new Scope(o,null,null),"user",action,null,null,"ok");
            return action.equals("artifacts")?files.artifacts(o):proposals.pending(o,actor);
        }
        fields(p,"id");
        UUID id=uuid(text(p,"id"));
        return switch(action) {
            case "download","preview" -> files.fetch(o,id,action);
            case "cancel","confirm" -> proposals.decide(o,actor,id,action);
            default -> throw new BusinessException("不支持的用户操作");
        };
    }

    private Object perform(Scope s,ToolAccess.Actor actor,String action,JsonNode p) {
        Grants g=guard.grants(s,true);
        return switch(action) {
            case "attach" -> {
                require(g.input(),"未授权附件");
                yield files.attach(s,p);
            }
            case "inputs" -> {
                fields(p); require(g.input(),"未授权附件");
                guard.audit(s,"model",action,null,null,"ok");
                yield files.inputs(s);
            }
            case "publish" -> {
                require(g.output(),"未授权成果输出");
                yield Map.of("id",files.store(s,p,false,"model"));
            }
            case "query","propose" -> {
                fields(p,"operation","params");
                require(g.query(),"未授权业务查询");
                guard.dataEnabled();
                String op=text(p,"operation");
                JsonNode params=p.path("params");
                if(action.equals("propose")) {
                    require(g.write(),"未授权业务提案");
                    yield proposals.propose(s,actor,op,params);
                }
                if(RegisteredActions.READ.equals(op)) yield proposals.query(s,actor,params);
                var data=business.query(actor,op,params,s.owner().deployment(),g.write());
                guard.audit(s,"model",action,null,op,"ok");
                yield data;
            }
            default -> throw new BusinessException("任务操作无效");
        };
    }
}
