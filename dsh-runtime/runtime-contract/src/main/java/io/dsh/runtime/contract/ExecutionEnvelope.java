package io.dsh.runtime.contract;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;

/**
 * Signed instruction from the dispatcher to one Worker. The JSON text is signed as-is with HMAC-SHA256 under the key
 * the dispatcher gave that Worker at start; the Worker verifies the signature before parsing it. Source and input travel next to the envelope and are
 * bound to it by SHA-256. Data credentials are never part of the envelope. {@code channel} is {@code dev}
 * (developer runs and previews) or {@code publish} (publish-link calls); there is no end-user identity.
 * {@code sourceChecked}: the control plane has a persisted successful Worker inspection for this tenant, exact source
 * hash and current validation policy. The Worker may skip parsing it again; sandbox hardening still runs.
 */
public record ExecutionEnvelope(UUID executionId, UUID tenantId, UUID appId, String environment, UUID revisionId,
                                String function, String sourceName, String sourceSha256, String inputSha256, String seedSha256,
                                String channel, String timezone, boolean dryRun, long deadlineMs,
                                long issuedAtEpochMs, long expiresAtEpochMs, boolean sourceChecked) {

    public ExecutionEnvelope(UUID executionId, UUID tenantId, UUID appId, String environment, UUID revisionId,
                             String function, String sourceName, String sourceSha256, String inputSha256, String seedSha256,
                             String channel, String timezone, boolean dryRun, long deadlineMs, long issuedAtEpochMs, long expiresAtEpochMs) {
        this(executionId, tenantId, appId, environment, revisionId, function, sourceName, sourceSha256, inputSha256, seedSha256,
                channel, timezone, dryRun, deadlineMs, issuedAtEpochMs, expiresAtEpochMs, false);
    }

    /** Length of the per-Worker envelope key. */
    public static final int KEY_BYTES = 32;

    /**
     * HMAC-SHA256 of the envelope with the key the dispatcher gave this Worker when it started it (the first stdin line,
     * see {@link WorkerDispatch.Handshake}). Only the dispatcher and that Worker hold the key; it costs microseconds,
     * where an Ed25519 signature and its verification cost about 0.7 ms of CPU per call.
     */
    public static String sign(byte[] key, String envelopeJson) {
        if (key == null || key.length != KEY_BYTES) throw new IllegalArgumentException("Envelope key required");
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(envelopeJson.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Envelope signing failed"); }
    }

    /** Constant-time check of {@link #sign}. */
    public static boolean verify(byte[] key, String envelopeJson, String signature) {
        if (key == null || key.length != KEY_BYTES || envelopeJson == null || signature == null) return false;
        try {
            return MessageDigest.isEqual(Base64.getDecoder().decode(signature),
                    Base64.getDecoder().decode(sign(key, envelopeJson)));
        } catch (IllegalArgumentException e) { return false; }
    }
}
