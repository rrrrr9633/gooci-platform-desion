package com.gooci.console.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gooci.console.common.AiFamily;
import com.gooci.console.common.BusinessException;
import com.gooci.console.common.YanweiApps;
import java.net.URI;
import java.util.*;
import static com.gooci.console.service.ExchangeCodec.*;
import static com.gooci.console.service.SkillLibrary.require;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Independent deployment allowlist, not authored by the model, tenant or action editor.
 * One contract per (deployment, enterprise, app, action). A dedicated 32-byte key per pack;
 * neither a launch ticket nor a model credential is valid on this channel. */
final class ActionContract {
    private static final String INVALID="应用未接入受控协议或版本已变化";
    private final JsonNode spec;
    final URI endpoint;
    final String pack;
    final String fingerprint;

    ActionContract(JsonNode definitions, RegisteredActions.Row row, String tenant, String deployment) {
        require(definitions.isArray() && definitions.size()<=2048,INVALID);
        JsonNode found=null;
        for (var c:definitions) {
            if (tenant.equals(c.path("enterpriseId").textValue()) && deployment.equals(c.path("deploymentId").textValue())
                    && row.app().equals(c.path("appCode").textValue()) && row.code().equals(c.path("actionCode").textValue())) {
                require(found==null,INVALID);
                found=c;
            }
        }
        require(found!=null,INVALID);
        spec=found;
        fields(spec,"protocol","deploymentId","enterpriseId","publicOrigin","appCode","appVersion","actionCode",
                "revision","method","path","target","permission","input","output","key");
        require("gooci.action.v1".equals(text(spec,"protocol")) && !AiFamily.member(row.app())
                && !"AI_ZHIGU".equals(row.app()) && row.app().matches("[A-Za-z0-9_-]{1,80}")
                && text(spec,"publicOrigin").equals(row.origin()) && text(spec,"target").equals(row.target())
                && text(spec,"permission").equals(row.permission()) && text(spec,"appVersion").equals(row.version())
                && row.version().matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,39}") && row.revision()>0
                && spec.path("revision").isInt() && spec.get("revision").intValue()==row.revision()
                && text(spec,"method").equals(row.method()) && text(spec,"path").equals(row.path())
                && row.path().matches("/api/mod/actions(/[A-Za-z0-9_-]+)+")
                && (row.type().equals("query") ? row.method().equals("GET") : row.type().equals("propose")
                    && Set.of("POST","PUT","PATCH","DELETE").contains(row.method())),INVALID);
        String origin=YanweiApps.origin(row.target());
        URI base=URI.create(origin);
        // Only the registered cloud origin, never an absolute action URL, port override or fallback route.
        require(origin.equals(row.origin()) && "https".equals(base.getScheme()) && base.getHost()!=null
                && base.getHost().matches("[a-z0-9.-]+\\.[a-z]{2,63}") && base.getRawUserInfo()==null
                && base.getPort()==-1 && origin.equals("https://"+base.getHost())
                && row.target().matches(java.util.regex.Pattern.quote(origin)+"(/[A-Za-z0-9_-]+)*/?"),INVALID);
        endpoint=URI.create(origin+row.path());
        pack=Optional.ofNullable(YanweiApps.packOf(row.app())).orElse(row.app());
        require(!pack.isBlank() && key().length==32 && !Arrays.equals(key(),new byte[32]),INVALID);
        schema(spec.path("input"));
        schema(spec.path("output"));
        require(row.type().equals("query") ? !spec.get("output").isEmpty() : spec.get("output").isEmpty(),INVALID);
        fingerprint=hash(json(spec).getBytes(UTF_8));
    }

    byte[] key() { return Base64.getDecoder().decode(text(spec,"key")); }
    JsonNode input() { return spec.get("input"); }

    // Closed, flat records. Exact integers only: the confirmation UI must be lossless in JS.
    private static void schema(JsonNode shape) {
        require(shape.isObject() && shape.size()<=16,INVALID);
        shape.fields().forEachRemaining(e->{
            String k=e.getKey();
            require(k.matches("[a-zA-Z][a-zA-Z0-9]{0,31}") && !k.matches("(?i).*(password|token|ticket|cookie|secret|auth|credential|apiKey|signatur|handoff|header|url|endpoint|tenant|enterpriseId|userId|role|permission|deploy|prototype|constructor|idempotency).*")
                    && e.getValue().isTextual() && e.getValue().textValue().matches("(string|integer|boolean)\\??"),INVALID);
        });
    }

    private static ObjectNode validate(JsonNode shape,JsonNode value) {
        String invalid="参数或结果不符合登记结构";
        require(value.isObject() && value.size()<=shape.size(),invalid);
        var sorted=new TreeMap<String,JsonNode>();
        shape.fields().forEachRemaining(e->{
            String type=e.getValue().textValue();
            JsonNode v=value.get(e.getKey());
            if(v==null && type.endsWith("?")) return;
            require(v!=null && switch(type.replace("?","")) {
                case "string" -> v.isTextual() && !v.textValue().isBlank() && v.textValue().length()<=512
                        && v.textValue().codePoints().noneMatch(c->Character.isISOControl(c)
                        || Character.getType(c)==Character.FORMAT || Character.getType(c)==Character.SURROGATE);
                case "integer" -> v.isInt();
                case "boolean" -> v.isBoolean();
                default -> false;
            },invalid);
            sorted.put(e.getKey(),v);
        });
        require(sorted.size()==value.size(),invalid);
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().setAll(sorted);
    }

    ObjectNode params(JsonNode value) {
        var result=validate(input(),value);
        require(json(result).getBytes(UTF_8).length<=2048,"动作参数过大");
        return result;
    }

    List<ObjectNode> results(JsonNode items) {
        require(items.isArray() && items.size()<=50,"应用结果无效");
        var rows=new ArrayList<ObjectNode>();
        items.forEach(v->rows.add(validate(spec.get("output"),v)));
        return rows;
    }
}
