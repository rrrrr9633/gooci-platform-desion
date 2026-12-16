package io.dsh.runtime.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.engine.*;
import io.dsh.runtime.persistence.*;
import java.util.function.Consumer;

/** Executed in a Worker JVM, never in the management HTTP process. */
public final class TransactionalActionRunner {
    private final ConnectionPools pools;
    public TransactionalActionRunner(ConnectionPools pools) { this.pools=pools; }
    public ExecutionResult execute(String source, JsonNode input, ExecutionIdentity identity,
                                   ExecutionLimits limits, DataAccess access, boolean readOnly, Consumer<JsonNode> logSink) {
        if (!access.tenantId().toString().equals(identity.tenantId()) || !access.appId().toString().equals(identity.appId())
                || !access.environment().name().equals(identity.environment()))
            throw DataRules.invalid("Execution identity does not match data capability");
        try(var session=new BusinessSession(pools,access,readOnly,Math.min(5000,limits.wallTimeMillis()))) {
            var result=new GraalActionEngine().execute(source,input,identity,limits,logSink,new TransactionCapability(session));
            session.commit(result.result());
            return result;
        }
    }
}
