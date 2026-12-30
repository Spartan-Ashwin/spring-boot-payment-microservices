package com.elos.payments.payment_processing_service.util;

import com.elos.payments.payment_processing_service.dto.PaymentRequestDTO;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

public final class RequestHashUtil {

    private RequestHashUtil() {
    }

    public static String sha256(PaymentRequestDTO request) {
        String merchantId = normalize(request.getMerchantTransactionId());
        String email = (request.getUser() != null && request.getUser().getEmail() != null)
                ? request.getUser().getEmail().trim().toLowerCase(Locale.ROOT)
                : "";
        BigDecimal normalizedAmount = request.getAmount() == null
                ? BigDecimal.ZERO
                : request.getAmount().stripTrailingZeros();
        String currency = request.getCurrency() == null
                ? ""
                : request.getCurrency().trim().toUpperCase(Locale.ROOT);

        String canonical = merchantId + "|" + email + "|" + normalizedAmount.toPlainString() + "|" + currency;
        return sha256Hex(canonical);
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
