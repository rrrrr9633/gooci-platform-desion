package com.gooci.console.service;

import com.gooci.console.common.BusinessException;
import com.gooci.console.common.ExtTargetSupport;
import com.gooci.console.service.ExchangeGuard.Scope;
import com.gooci.console.service.RegisteredActions.Call;
import java.net.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static com.gooci.console.service.ExchangeCodec.*;
import static com.gooci.console.service.SkillLibrary.require;
import static java.nio.charset.StandardCharsets.UTF_8;

@Component
final class ActionTransport {
    private final ExtTargetSupport.Policy policy;
    private final Semaphore capacity=new Semaphore(12);
    ActionTransport(@Value("${gooci.ext-allow-hosts:}") String hosts) {
        policy=ExtTargetSupport.policy(hosts,true);
    }
    boolean allowed(ActionContract c) {return policy.allowHosts().contains(c.endpoint.getHost());}

    // Resolve only at connect time. Return one checked address, keeping the original TLS name.
    private record Pinned(String host) implements DnsResolver {
        public String resolveCanonicalHostname(String name) throws UnknownHostException {
            if (!host.equals(name)) throw new UnknownHostException();
            return host;
        }
        public InetAddress[] resolve(String name) throws UnknownHostException {
            var addresses=InetAddress.getAllByName(resolveCanonicalHostname(name));
            for(var ip:addresses) {
                if(!routable(ip)) throw new UnknownHostException();
            }
            if(Thread.currentThread().isInterrupted()) throw new UnknownHostException();
            return new InetAddress[]{addresses[0]};
        }
        private boolean routable(InetAddress ip) {
            byte[] b=ip.getAddress();
            int x=b[0]&255,y=b[1]&255,z=b[2]&255;
            if(ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                    || ip.isSiteLocalAddress() || ip.isMulticastAddress()) return false;
            if(b.length==16) return (x&224)==32 && !(x==32 && (y==1 || y==2)) && !(x==63 && y==255);
            return x!=0 && x<224 && !(x==100 && y>=64 && y<=127)
                    && !(x==192 && (y==0 || y==88 && z==99))
                    && !(x==198 && (y==18 || y==19 || y==51 && z==100))
                    && !(x==203 && y==0 && z==113) && !ip.getHostAddress().equals("168.63.129.16");
        }
    }

    Object invoke(Scope s, Call call, UUID id) {
        require(capacity.tryAcquire(),"应用通道繁忙");
        try {
            var row=call.row();
            var c=call.contract();
            require(allowed(c),"应用地址不可用");
            boolean write=row.type().equals("propose");
            var claims=new LinkedHashMap<String,Object>();
            claims.put("protocol","gooci.action.v1");
            claims.put("aud",c.endpoint.toString());
            claims.put("deploymentId",s.owner().deployment());
            claims.put("enterId",s.owner().tenant());
            claims.put("userId",s.owner().user());
            claims.put("taskId",s.task());
            claims.put("versionId",s.version());
            claims.put("app",row.app());
            claims.put("pack",c.pack);
            claims.put("appVersion",row.version());
            claims.put("actionCode",row.code());
            claims.put("revision",row.revision());
            claims.put("method",row.method());
            claims.put("permission",row.permission());
            claims.put("dataRoles",call.roles());
            claims.put("requestId",id);
            claims.put("exp",Instant.now().getEpochSecond()+15);
            claims.put("args",call.args());
            String ticket=ModuleHandoffService.signedBytes(json(claims).getBytes(UTF_8),c.key());
            require(ticket.length()<7500,"应用请求过大");
            var req=new HttpUriRequestBase(row.method(),c.endpoint);
            req.setHeader("Accept","application/json");
            req.setHeader("Cache-Control","no-store");
            req.setHeader("X-Gooci-Action",ticket);
            if(write) {
                req.setHeader("Idempotency-Key",id.toString());
                req.setEntity(new ByteArrayEntity(json(call.args()).getBytes(UTF_8),ContentType.APPLICATION_JSON));
            }
            var task=new FutureTask<>(()->send(req,c.endpoint.getHost()));
            Thread.startVirtualThread(task);
            byte[] bytes;
            try { bytes=task.get(5,TimeUnit.SECONDS); }
            finally { req.cancel(); task.cancel(true); }
            var body=parse(utf8(bytes));
            fields(body,"requestId","requestHash","ok","items");
            require(id.toString().equals(text(body,"requestId")) && hash(ticket.getBytes(UTF_8)).equals(text(body,"requestHash"))
                    && body.path("ok").isBoolean() && body.get("ok").booleanValue(),"回执未确认");
            if(write) {
                require(!body.has("items"),"回执无效");
                return Map.of("id",id,"state","confirmed");
            }
            var items=c.results(body.path("items"));
            String data=json(items);
            require(!data.contains(text(body,"requestHash")) && !data.contains(textKey(c)),"应用结果无效");
            for(String part:ticket.split("\\.")) require(!data.contains(part),"应用结果无效");
            return Map.of("items",items);
        } catch(Exception failure) {
            if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new BusinessException("未收到有效应用回执");
        } finally {capacity.release();}
    }

    private String textKey(ActionContract c) {return Base64.getEncoder().encodeToString(c.key());}

    private byte[] send(HttpUriRequestBase req,String host) throws Exception {
        var pool=PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(new Pinned(host))
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(2))
                        .setSocketTimeout(Timeout.ofSeconds(4)).build()).build();
        try(var client=HttpClients.custom().setConnectionManager(pool).disableAutomaticRetries()
                .disableRedirectHandling().disableCookieManagement().disableContentCompression()
                .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false)
                        .setResponseTimeout(Timeout.ofSeconds(4)).build()).build();
            var r=client.executeOpen(null,req,null)) {
            require(r.getCode()==200 && r.countHeaders("Content-Type")==1 && !r.containsHeader("Content-Encoding")
                    && r.getFirstHeader("Content-Type").getValue().matches("(?i)application/json(; *charset=utf-8)?"),"回执无效");
            byte[] bytes=r.getEntity().getContent().readNBytes(32769);
            require(bytes.length<=32768,"回执过大");
            return bytes;
        }
    }
}
