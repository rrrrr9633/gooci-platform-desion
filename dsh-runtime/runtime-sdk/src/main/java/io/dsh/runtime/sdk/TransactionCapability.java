package io.dsh.runtime.sdk;

import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import io.dsh.runtime.engine.HostCapability;
import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.persistence.*;
import java.util.*;
import java.util.stream.Collectors;

/** Internal bridge: no connection, SQL, credential or physical identifier reaches JavaScript. */
public final class TransactionCapability implements HostCapability {
    private final BusinessSession session;
    private final InvocationJournal journal;
    private boolean inCallback;
    public TransactionCapability(BusinessSession session) { this(session, new InvocationJournal()); }
    public TransactionCapability(BusinessSession session, InvocationJournal journal) { this.session=session; this.journal=journal; }

    @Override public String call(String operation, String payload) {
        long started=System.nanoTime();
        String entity=null;
        try {
            Object value; Integer affected=null;
            if (operation.equals("fail")) {
                session.fail(); throw new PlatformException(ErrorCode.TRANSACTION_ABORTED,"Explicit action failure");
            } else if (operation.equals("tx.enter")) {
                if (inCallback || session.rollbackOnly()) throw DataRules.invalid("ctx.tx 不能嵌套，也不能在失败后继续使用", DataRules.detail("rule","tx"));
                inCallback=true; value=null;
            } else if (operation.equals("tx.exit")) {
                if (!inCallback) throw DataRules.invalid("Transaction callback missing");
                inCallback=false; value=null;
            } else if (operation.equals("tx.abort")) {
                session.fail(); inCallback=false; value=null;
            } else {
                Command c=command(payload);
                entity=DataRules.echoable(c.entity)?c.entity:null;
                value=switch(operation) {
                    case "db.select" -> c.query!=null && Boolean.TRUE.equals(c.query.withTotal()) ? session.page(c.entity,c.query) : session.select(c.entity,c.query);
                    case "db.count" -> session.count(c.entity,c.where);
                    case "db.aggregate" -> session.aggregate(c.entity,c.aggregate);
                    case "db.get" -> session.get(c.entity,uuid(c.id,"id"));
                    case "db.insert" -> session.insert(c.entity,c.values);
                    case "db.update" -> session.update(c.entity,c.values,c.where);
                    case "db.delete" -> session.delete(c.entity,c.where);
                    case "db.updateIfVersion" -> session.updateIfVersion(c.entity,uuid(c.id,"id"),required(c.version,"version"),c.values);
                    case "db.decrementIfEnough" -> session.decrementIfEnough(c.entity,c.where,c.field,required(c.amount,"amount"));
                    default -> throw DataRules.invalid("Unsupported data capability");
                };
                affected=value instanceof Integer n?n:value instanceof Long n?(int)Math.min(Integer.MAX_VALUE,n):value instanceof List<?> l?l.size()
                        :value instanceof Map<?,?> m&&m.get("rows") instanceof List<?> rows?rows.size():operation.equals("db.get")?(value==null?0:1):1;
                journal.trace(operation,entity,affected,elapsed(started),null);
            }
            var result=new LinkedHashMap<String,Object>();result.put("ok",true);result.put("value",value);
            return DataJson.bounded(result);
        } catch(RuntimeException e) {
            session.fail();
            var error=e instanceof PlatformException p?p:DataRules.invalid("数据操作参数无效",DataRules.detail("rule","arguments"));
            if (operation.startsWith("db.")) {
                journal.dataFailure(operation,error);
                journal.trace(operation,entity,null,elapsed(started),error.code().name());
            }
            var reply=new LinkedHashMap<String,Object>();
            reply.put("ok",false);reply.put("code",error.code().name());reply.put("message",error.getMessage());
            if(error.details().containsKey("entity"))reply.put("entity",error.details().get("entity"));
            if(error.details().containsKey("field"))reply.put("field",error.details().get("field"));
            return DataJson.write(reply);
        }
    }

    private static Command command(String payload) {
        try {
            var c=DataJson.MAPPER.readValue(payload,Command.class);
            if(c==null)throw DataRules.invalid("Command required");
            return c;
        } catch(UnrecognizedPropertyException e) {
            String name=String.valueOf(e.getPropertyName());
            throw DataRules.invalid(name.matches("[A-Za-z_][A-Za-z0-9_]{0,63}")?"不支持的参数 "+name:"包含不支持的参数",
                    DataRules.detail("rule","arguments","hint","查询只支持 where、fields、orderBy、limit、offset、withTotal、include；aggregate 只支持 where、groupBy、metrics"));
        } catch(MismatchedInputException e) {
            String path=e.getPath().stream().map(r->r.getFieldName()!=null?r.getFieldName():"["+r.getIndex()+"]")
                    .filter(s->s.matches("[A-Za-z_\\[\\]0-9]{1,64}")).collect(Collectors.joining("."));
            throw DataRules.invalid(path.isEmpty()?"参数类型不正确":"参数 "+path+" 的类型不正确",
                    DataRules.detail("rule","arguments","hint","数字和布尔值不要加引号；fields、groupBy 为字符串数组"));
        } catch(PlatformException e) { throw e;
        } catch(Exception e) { throw DataRules.invalid("数据操作参数无效",DataRules.detail("rule","arguments")); }
    }
    private static UUID uuid(String value,String name) {
        try { return UUID.fromString(Objects.requireNonNull(value)); }
        catch(RuntimeException e) { throw DataRules.invalid(name+" 必须是 UUID 字符串",DataRules.detail("rule","arguments")); }
    }
    private static <T> T required(T value,String name) {
        if(value==null)throw DataRules.invalid("缺少参数 "+name,DataRules.detail("rule","arguments"));
        return value;
    }
    private static long elapsed(long started) { return (System.nanoTime()-started)/1_000_000; }
    public record Command(String entity, Query query, Map<String,Object> values, Object where,
                          String id, Long version, String field, Long amount, Aggregate aggregate) {}
}
