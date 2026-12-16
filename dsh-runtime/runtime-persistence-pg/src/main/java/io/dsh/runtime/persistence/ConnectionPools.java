package io.dsh.runtime.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.dsh.runtime.contract.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;

/**
 * Business connections of the trusted runtime process: one pool per target database and shared login role, so the
 * number of connections depends on the database concurrency, not on how many tenants or applications exist. A pool
 * holds at most {@code connections} connections (the node's database concurrency; {@link CapacityGate} admits no more
 * sessions than that), keeps a few warm and closes idle ones after a minute. At most 16 targets are pooled; a new
 * target closes the least recently used pool that has no connection checked out. A target is the database endpoint,
 * login role and SSL mode; changed credentials of a target (a rotated password) replace its pool.
 */
public final class ConnectionPools implements AutoCloseable {
    private static final int WARM = 8;
    /** Access order: the first entry is the least recently used pool. */
    private final LinkedHashMap<String, Entry> pools = new LinkedHashMap<>(16, 0.75f, true);
    private final int connections, maxPools;

    public ConnectionPools() { this(32); }

    /** @param connections physical connections per target database, normally the node's database concurrency */
    public ConnectionPools(int connections) { this(connections, 16); }

    ConnectionPools(int connections, int maxPools) {
        if (connections < 1 || connections > 1024 || maxPools < 1) throw new IllegalArgumentException("1..1024 connections per database");
        this.connections = connections; this.maxPools = maxPools;
    }

    public int connections() { return connections; }

    public Connection acquire(PgCredentials credentials) throws SQLException {
        String key = credentials.url() + "|" + credentials.username() + "|" + credentials.sslMode();
        Entry entry;
        HikariDataSource retired = null;
        synchronized (this) {
            entry = pools.get(key);
            // A rotated login secret gets a new pool; connections of the old one finish their transactions first.
            boolean changed = entry != null && !entry.credentials.properties().equals(credentials.properties());
            if (entry == null || changed) {
                String idle = entry == null && pools.size() >= maxPools ? leastRecentlyUsedIdle() : null;
                var config = new HikariConfig();
                config.setJdbcUrl(credentials.url());
                config.setDataSourceProperties(credentials.properties());
                config.setMaximumPoolSize(connections); config.setMinimumIdle(Math.min(WARM, connections));
                config.setConnectionTimeout(3000); config.setValidationTimeout(1000);
                // Idle connections are probed in the background, so a checkout rarely needs its own validation round trip
                // (see RuntimeApiApplication: com.zaxxer.hikari.aliveBypassWindowMs).
                config.setKeepaliveTime(30_000);
                config.setInitializationFailTimeout(-1);
                config.setMaxLifetime(1_800_000); config.setIdleTimeout(60_000);
                config.setPoolName("dsh-business-" + Integer.toHexString(key.hashCode()));
                var pool = new HikariDataSource(config);
                if (changed) retired = entry.pool;
                else if (idle != null) retired = pools.remove(idle).pool;
                entry = new Entry(credentials, pool);
                pools.put(key, entry);
            }
            entry.checkouts++;
        }
        try {
            // Outside the lock: no new caller can reach a retired pool, and closing its connections may wait on the network.
            if (retired != null) retired.close();
            return entry.pool.getConnection();
        } finally {
            synchronized (this) { entry.checkouts--; }
        }
    }

    /** The least recently used target whose pool is not in use; fails when every pool is in use. */
    private String leastRecentlyUsedIdle() {
        for (var target : pools.entrySet()) if (!target.getValue().inUse()) return target.getKey();
        throw new PlatformException(ErrorCode.RESOURCE_LIMIT, "Database pool budget reached");
    }

    @Override public synchronized void close() { pools.values().forEach(e -> e.pool.close()); pools.clear(); }

    /** Pools currently open (tests). */
    synchronized int size() { return pools.size(); }

    private static final class Entry {
        final PgCredentials credentials;
        final HikariDataSource pool;
        /** Callers that reached this pool under the lock and are still getting their connection; guarded by the lock. */
        int checkouts;

        Entry(PgCredentials credentials, HikariDataSource pool) { this.credentials = credentials; this.pool = pool; }

        /** Closing a pool in use would abort a connection that a caller is getting or still holds. */
        boolean inUse() { return checkouts > 0 || pool.getHikariPoolMXBean().getActiveConnections() > 0; }
    }
}
