package io.dsh.runtime.dispatcher;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Trusted dispatcher configuration. {@code workerCommand} launches one Worker JVM, for example
 * {@code [/path/java, -Xmx256m, --enable-native-access=ALL-UNNAMED, -jar, runtime-worker-exec.jar]}; the dispatcher
 * appends {@code --dispatch --slots <workerSlots>} itself. Workers need no network, so the command may start them in a
 * sandbox without it.
 * <p>
 * The pool keeps {@code workers} Worker processes running (default: enough for the database concurrency,
 * {@code ceil(dsh.capacity.db-concurrency / workerSlots)}), each running up to {@code workerSlots} invocations of any
 * tenant, application and environment at once. A process is replaced after {@code workerReuse} invocations or
 * {@code workerMaxAgeMs}. Envelopes are signed with a random key per Worker process, handed to it over its stdin pipe
 * when it starts. Concurrency is not configured here: every function call holds one permit of the database concurrency
 * from before dispatch until its Worker replied.
 * <p>
 * Former properties ({@code standby-workers}, {@code idle-workers}, {@code worker-idle-ms}, {@code max-concurrent},
 * {@code max-per-tenant}, {@code envelope-*-key-path}) are ignored.
 */
@ConfigurationProperties("dsh.dispatch")
public record DispatchProperties(boolean enabled, List<String> workerCommand, Long startupBudgetMs, Long deadlineMs, String timezone,
                                 Integer workers, Integer workerSlots, Long workerReuse, Long workerMaxAgeMs) {
    public DispatchProperties {
        workerCommand = workerCommand == null ? List.of() : List.copyOf(workerCommand);
        startupBudgetMs = startupBudgetMs == null ? 20_000L : startupBudgetMs;
        deadlineMs = deadlineMs == null ? 5_000L : deadlineMs;
        timezone = timezone == null ? "Asia/Shanghai" : java.time.ZoneId.of(timezone).getId();
        workerSlots = workerSlots == null ? 8 : workerSlots;
        workerReuse = workerReuse == null ? 1_000_000L : workerReuse;
        workerMaxAgeMs = workerMaxAgeMs == null ? 4 * 3_600_000L : workerMaxAgeMs;
        if (startupBudgetMs < 1_000 || startupBudgetMs > 120_000 || deadlineMs < 100 || deadlineMs > 30_000
                || (workers != null && (workers < 0 || workers > 256)) || workerSlots < 1 || workerSlots > 64
                || workerReuse < 1 || workerReuse > 1_000_000_000L || workerMaxAgeMs < 60_000 || workerMaxAgeMs > 86_400_000)
            throw new IllegalArgumentException("Invalid dispatch limits");
    }
}
