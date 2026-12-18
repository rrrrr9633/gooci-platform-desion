package com.yanwei.platform.identity;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * @ClassName HandoffTickets
 * @Description 核验谷器签发的跳转票。格式 body.sig，HMAC-SHA256
 */
public final class HandoffTickets {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private HandoffTickets() {
    }

    public static Map<String, Object> parse(String secret, String token) {
        if (secret == null || secret.isBlank()) throw new IllegalArgumentException("未配置跳转密钥");
        if (token == null || token.isBlank()) throw new IllegalArgumentException("缺少跳转票");
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1) throw new IllegalArgumentException("跳转票无效");
        String body = token.substring(0, dot);
        String sig = token.substring(dot + 1);
        String expect = sign(secret, body);
        if (!MessageDigest.isEqual(
                expect.getBytes(StandardCharsets.US_ASCII),
                sig.getBytes(StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException("跳转票无效");
        }
        Map<String, Object> payload;
        try {
            payload = MAPPER.readValue(Base64.getUrlDecoder().decode(body), MAP);
        } catch (Exception e) {
            throw new IllegalArgumentException("跳转票无效");
        }
        Object exp = payload.get("exp");
        long until = exp instanceof Number n ? n.longValue() : 0L;
        if (until <= Instant.now().getEpochSecond()) throw new IllegalArgumentException("跳转票已过期");
        Object uid = payload.get("uid");
        if (uid == null || uid.toString().isBlank()) throw new IllegalArgumentException("跳转票没有账号");
        return payload;
    }

    private static String sign(String secret, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(body.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new IllegalArgumentException("跳转票无效");
        }
    }
}
