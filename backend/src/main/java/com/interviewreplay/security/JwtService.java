package com.interviewreplay.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.config.SecurityProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * 轻量 HS256 JWT 实现（不依赖第三方 JWT 库）：
 * header.payload.signature，签名 = HMAC-SHA256(header + "." + payload, secret)。
 * 校验时用常量时间比较签名，并检查 exp 过期时间。
 */
@Component
public class JwtService {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final ObjectMapper JSON = new ObjectMapper();

    private final SecurityProperties properties;

    public JwtService(SecurityProperties properties) {
        this.properties = properties;
    }

    public record Claims(long userId, String username, long expiresAtEpochSeconds) {
    }

    public long ttlSeconds() {
        return Math.max(60L, properties.getTokenTtlHours() * 3600L);
    }

    public String issue(long userId, String username) {
        long now = Instant.now().getEpochSecond();
        long exp = now + ttlSeconds();
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "HS256");
        header.put("typ", "JWT");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", String.valueOf(userId));
        payload.put("username", username);
        payload.put("iat", now);
        payload.put("exp", exp);
        try {
            String headerPart = ENCODER.encodeToString(JSON.writeValueAsBytes(header));
            String payloadPart = ENCODER.encodeToString(JSON.writeValueAsBytes(payload));
            String signingInput = headerPart + "." + payloadPart;
            String signature = ENCODER.encodeToString(sign(signingInput));
            return signingInput + "." + signature;
        } catch (Exception ex) {
            throw new IllegalStateException("JWT 签发失败", ex);
        }
    }

    public Claims parse(String token) {
        if (token == null || token.isBlank()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        String signingInput = parts[0] + "." + parts[1];
        try {
            byte[] expected = sign(signingInput);
            byte[] actual = DECODER.decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED);
            }
            JsonNode payload = JSON.readTree(DECODER.decode(parts[1]));
            long exp = payload.path("exp").asLong(0L);
            if (exp <= Instant.now().getEpochSecond()) {
                throw new BusinessException(ErrorCode.UNAUTHORIZED);
            }
            long userId = Long.parseLong(payload.path("sub").asText());
            String username = payload.path("username").asText("");
            return new Claims(userId, username, exp);
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
    }

    private byte[] sign(String signingInput) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(properties.getJwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
    }
}
