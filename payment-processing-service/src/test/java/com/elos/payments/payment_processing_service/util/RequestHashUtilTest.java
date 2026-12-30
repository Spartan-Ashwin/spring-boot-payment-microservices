package com.elos.payments.payment_processing_service.util;

import com.elos.payments.payment_processing_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_processing_service.dto.UserDTO;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class RequestHashUtilTest {

    @Test
    void producesSameHashForEquivalentNormalizedRequests() {
        PaymentRequestDTO a = build("m-1", "User@Example.com", new BigDecimal("100.0"), "usd");
        PaymentRequestDTO b = build("m-1", "user@example.com", new BigDecimal("100.00"), "USD");

        assertEquals(RequestHashUtil.sha256(a), RequestHashUtil.sha256(b));
    }

    @Test
    void producesDifferentHashWhenAmountOrCurrencyChanges() {
        PaymentRequestDTO base = build("m-1", "user@example.com", new BigDecimal("100.00"), "USD");
        PaymentRequestDTO diffAmount = build("m-1", "user@example.com", new BigDecimal("101.00"), "USD");
        PaymentRequestDTO diffCurrency = build("m-1", "user@example.com", new BigDecimal("100.00"), "EUR");

        assertNotEquals(RequestHashUtil.sha256(base), RequestHashUtil.sha256(diffAmount));
        assertNotEquals(RequestHashUtil.sha256(base), RequestHashUtil.sha256(diffCurrency));
    }

    private PaymentRequestDTO build(String merchantId, String email, BigDecimal amount, String currency) {
        UserDTO user = new UserDTO();
        user.setEmail(email);
        PaymentRequestDTO dto = new PaymentRequestDTO();
        dto.setMerchantTransactionId(merchantId);
        dto.setUser(user);
        dto.setAmount(amount);
        dto.setCurrency(currency);
        return dto;
    }
}
