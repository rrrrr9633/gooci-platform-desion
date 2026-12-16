package io.dsh.runtime.persistence;

import static org.junit.jupiter.api.Assertions.*;

import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Business pools per target against the authorized remote database. The test only opens connections with the master
 * role (pools do not check privileges; business sessions do) and creates no schema, table or role. The two SSL modes
 * of the one authorized database are two targets.
 */
@EnabledIfEnvironmentVariable(named = "DSH_REMOTE_PG_TESTS", matches = "true")
class RemoteConnectionPoolsTest {
    private final PgCredentials plain = credentials("disable", System.getenv("DB_MASTER_PASSWORD"));
    private final PgCredentials encrypted = credentials("require", System.getenv("DB_MASTER_PASSWORD"));

    @Test void aNewTargetClosesTheLeastRecentlyUsedIdlePool() throws Exception {
        try (var pools = new ConnectionPools(1, 1); var other = new ConnectionPools(1, 1)) {
            int first = backend(pools, plain);
            assertEquals(first, backend(pools, plain), "an idle pool keeps its connection");
            backend(pools, encrypted);
            try (var probe = other.acquire(plain)) { assertTrue(exited(probe, first), "the least recently used pool was closed"); }
        }
    }

    @Test void theBudgetFailsOnlyWhileEveryPoolIsInUse() throws SQLException {
        try (var pools = new ConnectionPools(1, 1)) {
            var held = pools.acquire(plain);
            try {
                var error = assertThrows(PlatformException.class, () -> pools.acquire(encrypted));
                assertEquals(ErrorCode.RESOURCE_LIMIT, error.code());
                assertTrue(held.isValid(2), "a pool in use is never closed");
            } finally { held.close(); }
            try (var connection = pools.acquire(encrypted)) { assertTrue(connection.isValid(2)); }
        }
    }

    @Test void changedCredentialsOfATargetReplaceItsPool() throws Exception {
        try (var pools = new ConnectionPools(1); var other = new ConnectionPools(1)) {
            int replaced = backend(pools, plain);
            // A rotated password is a change of the same target: the old pool is closed, the new one uses the new secret.
            assertThrows(SQLException.class, () -> pools.acquire(credentials("disable", "rotated-" + System.nanoTime())).close());
            try (var probe = other.acquire(plain)) { assertTrue(exited(probe, replaced), "the replaced pool was closed"); }
            assertNotEquals(replaced, backend(pools, plain));
        }
    }

    @Test void checkoutWaitsForAConnectionReleasedAfterOneSecond() throws Exception {
        try (var pools = new ConnectionPools(1); var held = pools.acquire(plain);
             var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var started = new java.util.concurrent.CountDownLatch(1);
            var waiting = executor.submit(() -> {
                started.countDown();
                try (var connection = pools.acquire(plain)) { return connection.isValid(2); }
            });
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
            Thread.sleep(1500);
            assertFalse(waiting.isDone(), "checkout still waits within the bounded three-second budget");
            held.close();
            assertTrue(waiting.get(2, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    private static int backend(ConnectionPools pools, PgCredentials credentials) throws SQLException {
        try (var connection = pools.acquire(credentials); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT pg_catalog.pg_backend_pid()")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    /** Closing a pool ends its server backends shortly after, not synchronously. */
    private static boolean exited(Connection connection, int backend) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            try (var statement = connection.prepareStatement("SELECT count(*) FROM pg_catalog.pg_stat_activity WHERE pid = ?")) {
                statement.setInt(1, backend);
                try (var rows = statement.executeQuery()) { rows.next(); if (rows.getLong(1) == 0) return true; }
            }
            Thread.sleep(100);
        }
        return false;
    }

    private static PgCredentials credentials(String sslMode, String password) {
        String host = System.getenv().getOrDefault("DB_MASTER_HOST", "192.168.0.223");
        if (!"192.168.0.223".equals(host)) throw new IllegalStateException("Authorized remote host required");
        if (password == null || password.isBlank()) throw new IllegalStateException("DB_MASTER_PASSWORD required");
        return new PgCredentials(host, 5432, "gooci_dsh_apps", System.getenv().getOrDefault("DB_MASTER_USERNAME", "postgres"), password, sslMode);
    }
}
