package com.gooci.console.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * @ClassName OpsAuditChain
 * @Description 审计日志哈希链。只追加，改一条后面全断
 * @author GooCi
 * @date 2026-12-13
 */
public final class OpsAuditChain {

    public static final String GENESIS = "0000000000000000000000000000000000000000000000000000000000000000";

    private OpsAuditChain() {
    }

    public static String digest(
            String prevHash,
            String actorName,
            String enterName,
            String actionName,
            String targetText,
            String resultText,
            String occurredIso) {
        String payload = String.join("\n",
                blank(prevHash),
                blank(actorName),
                blank(enterName),
                blank(actionName),
                blank(targetText),
                blank(resultText),
                blank(occurredIso));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] raw = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(raw.length * 2);
            for (byte item : raw) {
                hex.append(String.format("%02x", item));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public static String shortHash(String chainHash) {
        if (chainHash == null || chainHash.length() < 8) {
            return chainHash == null ? "" : chainHash;
        }
        return chainHash.substring(0, 8);
    }

    public static String blank(String value) {
        return value == null ? "" : value;
    }
}
