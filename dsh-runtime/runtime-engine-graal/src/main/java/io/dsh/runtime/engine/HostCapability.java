package io.dsh.runtime.engine;

/** Optional host capability bound by a trusted launcher; only JSON strings cross this boundary. */
@FunctionalInterface
public interface HostCapability {
    String call(String operation, String payload);
    HostCapability NONE = (operation, payload) -> { throw new IllegalArgumentException("Capability unavailable"); };
}
