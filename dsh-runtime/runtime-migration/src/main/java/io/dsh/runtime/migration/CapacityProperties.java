package io.dsh.runtime.migration;

import io.dsh.runtime.persistence.CapacityGate;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The runtime's capacity setting. {@code dbConcurrency}: operations of this node that hold a business transaction at
 * once (function calls, page queries, dev data, CRUD); it also sizes the business connection pool. Beyond it requests
 * wait up to {@code queueWaitMs}, at most {@code queueLimit} of them. There is no per-tenant or per-application limit.
 * See docs/m5-capacity.md: 32 is the starting point for an 8-core PostgreSQL, to be confirmed by load tests.
 */
@ConfigurationProperties("dsh.capacity")
public record CapacityProperties(Integer dbConcurrency, Long queueWaitMs, Integer queueLimit) {
    public CapacityProperties {
        dbConcurrency = dbConcurrency == null ? 32 : dbConcurrency;
        queueWaitMs = queueWaitMs == null ? 1000L : queueWaitMs;
        queueLimit = queueLimit == null ? 5000 : queueLimit;
    }

    public CapacityGate.Settings settings() { return new CapacityGate.Settings(dbConcurrency, queueWaitMs, queueLimit); }
}
