package io.dsh.runtime.migration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.nio.file.Path;
import java.util.Set;

@ConfigurationProperties("dsh.data")
public record DataProperties(boolean enabled, Path masterKeyPath, Set<String> allowedTargets, String objectPrefix) {
    public DataProperties {
        allowedTargets = allowedTargets == null ? Set.of("192.168.0.223:5432/gooci_dsh_apps") : Set.copyOf(allowedTargets);
        // Empty in deployments (readable application schemas); dsh_rt_test_<8 hex>_ isolates database tests.
        objectPrefix = objectPrefix == null ? "" : objectPrefix;
        if (!objectPrefix.matches("(dsh_rt_test_[a-f0-9]{8}_)?")) throw new IllegalArgumentException("Invalid managed object prefix");
    }
}
