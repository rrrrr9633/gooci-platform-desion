package io.dsh.runtime.contract;

import java.util.UUID;

/** Signed, data-free source inspection. Bump VERSION when the parser or synchronous-code rules change. */
public final class SourceValidation {
    private SourceValidation() {}
    public static final String OPERATION = "validate-source";
    // SHA-256 of the pinned Acorn bytes followed by sync-guard.js; verified against the Worker resources in tests.
    public static final String VERSION = "sync-v1-35c31addda4aca45de9c6ec7e8210fdb34aec836e34eedd4a55def90b1eac093";
    public static final long WALL_TIME_MS = 10_000;

    public record Envelope(String operation, UUID executionId, String sourceName, String sourceSha256,
                           String policyVersion, long issuedAtEpochMs, long expiresAtEpochMs) {}
}
