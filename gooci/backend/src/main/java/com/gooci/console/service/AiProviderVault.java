package com.gooci.console.service;

import com.gooci.console.common.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.Consumer;

/** Provider secrets belong to one enterprise. Only the wrapping key is server-wide. */
@Service
public class AiProviderVault {
    private static final List<String> PROVIDERS = List.of("deepseek-official", "custom");
    private final JdbcTemplate db;
    private final SecretKeySpec master;
    private final SecureRandom random = new SecureRandom();

    public AiProviderVault(JdbcTemplate db, @Value("${GOOCI_AI_MASTER_KEY:}") String encoded) {
        this.db = db;
        SecretKeySpec wrapping = null;
        try {
            byte[] key = Base64.getDecoder().decode(encoded.strip());
            if (key.length == 32) wrapping = new SecretKeySpec(key, "AES");
        } catch (IllegalArgumentException ignored) { /* No writes without a valid wrapping key. */ }
        master = wrapping;
    }

    public record Status(String provider, boolean configured, boolean enabled, boolean writable) {}

    private static void validate(String enterprise, String provider) {
        if (enterprise == null || enterprise.isBlank() || provider == null || !PROVIDERS.contains(provider))
            throw new BusinessException("企业或供应商无效");
    }

    private String crypt(String enterprise, String provider, String text, boolean seal) {
        if (master == null) throw new BusinessException("请先在服务端配置 GOOCI_AI_MASTER_KEY（Base64 编码的 32 字节密钥）");
        try {
            byte[] iv = new byte[12];
            byte[] input;
            if (seal) {
                random.nextBytes(iv);
                input = text.getBytes(StandardCharsets.UTF_8);
            } else {
                byte[] stored = Base64.getDecoder().decode(text);
                if (stored.length <= iv.length + 16) throw new GeneralSecurityException();
                System.arraycopy(stored, 0, iv, 0, iv.length);
                input = Arrays.copyOfRange(stored, iv.length, stored.length);
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(seal ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, master, new GCMParameterSpec(128, iv));
            // A ciphertext moved to another tenant/provider must fail authentication.
            cipher.updateAAD(("gooci-model-v2\0" + enterprise + "\0" + provider).getBytes(StandardCharsets.UTF_8));
            byte[] result = cipher.doFinal(input);
            if (!seal) return new String(result, StandardCharsets.UTF_8);
            byte[] stored = Arrays.copyOf(iv, iv.length + result.length);
            System.arraycopy(result, 0, stored, iv.length, result.length);
            return Base64.getEncoder().encodeToString(stored);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new BusinessException("企业密钥处理失败，请检查服务端主密钥");
        }
    }

    // No legacy table, environment key, or other enterprise can supply a missing credential.
    private Status load(String enterprise, String provider, Consumer<String> use) {
        validate(enterprise, provider);
        return db.query("""
                SELECT enabled,sealed_key FROM gooci_console.tr_ai_model_provider
                WHERE ts_enter_id=? AND provider=?
                """, rs -> {
            if (!rs.next()) return new Status(provider, false, false, master != null);
            boolean enabled = rs.getBoolean(1);
            String sealed = rs.getString(2);
            if (sealed == null || sealed.isBlank()) return new Status(provider, false, false, master != null);
            String key;
            try { key = crypt(enterprise, provider, sealed, false); }
            catch (BusinessException invalid) { return new Status(provider, false, enabled, master != null); }
            if (enabled) use.accept(key);
            return new Status(provider, true, enabled, master != null);
        }, enterprise, provider);
    }

    public List<Status> statuses(String enterprise) {
        return PROVIDERS.stream().map(p -> load(enterprise, p, ignored -> {})).toList();
    }

    String activeKey(String enterprise, String provider) {
        String[] result = {""};
        load(enterprise, provider, value -> result[0] = value);
        return result[0];
    }

    @Transactional
    public List<Status> update(String enterprise, String provider, boolean enabled, boolean clear, String key) {
        validate(enterprise, provider);
        if (clear && enabled || key != null && (clear || !enabled || !key.strip().matches("[!-~]{1,4096}")))
            throw new BusinessException("供应商或密钥格式无效");
        if (key != null) {
            String sealed = crypt(enterprise, provider, key.strip(), true);
            db.update("""
                    INSERT INTO gooci_console.tr_ai_model_provider(ts_enter_id,provider,enabled,sealed_key)
                    VALUES(?,?,true,?) ON CONFLICT(ts_enter_id,provider) DO UPDATE
                    SET enabled=true,sealed_key=excluded.sealed_key,updated_at=now()
                    """, enterprise, provider, sealed);
        } else {
            if (enabled && !load(enterprise, provider, ignored -> {}).configured())
                throw new BusinessException("请先为当前企业配置可用密钥");
            db.update("""
                    UPDATE gooci_console.tr_ai_model_provider SET enabled=?,
                    sealed_key=CASE WHEN ? THEN NULL ELSE sealed_key END,updated_at=now()
                    WHERE ts_enter_id=? AND provider=?
                    """, enabled, clear, enterprise, provider);
        }
        return statuses(enterprise);
    }
}
