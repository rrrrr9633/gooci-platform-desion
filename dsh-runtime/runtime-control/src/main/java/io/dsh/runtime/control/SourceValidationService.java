package io.dsh.runtime.control;

import io.dsh.runtime.contract.ErrorCode;
import io.dsh.runtime.contract.PlatformException;
import io.dsh.runtime.contract.SourceValidation;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** Successful checks survive API/Worker restarts and are scoped by tenant, exact source hash and rule version. */
public final class SourceValidationService {
    private final JdbcTemplate jdbc;
    private final String table, version;
    private final Supplier<SourceValidator> validators;
    private final ConcurrentHashMap<Key, CompletableFuture<Void>> pending = new ConcurrentHashMap<>();
    private record Key(UUID tenant, String hash) {}

    public SourceValidationService(DataSource dataSource, String schema, Supplier<SourceValidator> validators) {
        this(dataSource, schema, validators, SourceValidation.VERSION);
    }

    SourceValidationService(DataSource dataSource, String schema, Supplier<SourceValidator> validators, String version) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.table = '"' + ControlProperties.validateSchema(schema) + "\".source_validations";
        this.validators = validators;
        this.version = version;
    }

    /** No failed, interrupted or unavailable inspection can create a successful validation record. */
    public void ensure(UUID tenant, String name, String hash, String source) {
        if (!AppRevisionService.sha256(source.getBytes(StandardCharsets.UTF_8)).equals(hash))
            throw new PlatformException(ErrorCode.INTERNAL_ERROR, "Source validation hash mismatch");
        var key = new Key(tenant, hash);
        var owned = new CompletableFuture<Void>();
        var existing = pending.putIfAbsent(key, owned);
        if (existing != null) {
            try { existing.join(); }
            catch (CompletionException e) {
                if (e.getCause() instanceof RuntimeException failure) throw failure;
                throw e;
            }
            return;
        }
        try {
            if (jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM " + table
                    + " WHERE tenant_id=? AND source_sha256=? AND policy_version=?)", Boolean.class, tenant, hash, version)) {
                owned.complete(null);
                return;
            }
            var validator = validators.get();
            if (validator == null) throw new PlatformException(ErrorCode.INTERNAL_ERROR, "源码校验 Worker 未配置",
                    java.util.Map.of("rule", "source_validation_unavailable"));
            validator.validate("functions/" + name + ".mjs", source);
            jdbc.update("INSERT INTO " + table + " (tenant_id, source_sha256, policy_version) VALUES (?, ?, ?)"
                    + " ON CONFLICT DO NOTHING", tenant, hash, version);
            owned.complete(null);
        } catch (RuntimeException | Error failure) {
            owned.completeExceptionally(failure);
            throw failure;
        } finally {
            pending.remove(key, owned);
        }
    }
}
