package com.elos.payments.payment_validation_service.util;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

@Component
public class HmacUtil {
    private static final String ALGORITHM = "HmacSHA256";

    public String buildCanonicalPayload(String timestamp, String nonce, String rawBody) {
        return timestamp + "." + nonce + "." + (rawBody == null ? "" : rawBody);
    }

    public String calculateHmac(String data, String secret) throws Exception {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("HMAC secret must not be blank");
        }
        String payload = data == null ? "" : data;
        Mac mac = Mac.getInstance(ALGORITHM);
        SecretKeySpec secretKeySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM);
        mac.init(secretKeySpec);
        byte[] hmacBytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(hmacBytes);
    }

    public boolean verifyHmac(String signature, String data, String secret) throws Exception {
        if (signature == null || signature.isBlank() || secret == null || secret.isBlank()) {
            return false;
        }
        String calculatedSignature = calculateHmac(data, secret);
        byte[] expectedBytes = calculatedSignature.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = signature.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, providedBytes);
    }
}
