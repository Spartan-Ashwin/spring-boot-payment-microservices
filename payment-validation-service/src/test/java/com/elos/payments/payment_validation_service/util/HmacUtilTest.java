package com.elos.payments.payment_validation_service.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HmacUtilTest {

    private final HmacUtil hmacUtil = new HmacUtil();
    private static final String TEST_SECRET = "unit-test-dummy-secret";

    @Test
    void verifiesValidCanonicalSignature() throws Exception {
        String payload = hmacUtil.buildCanonicalPayload("1700000000", "nonce-123", "{\"amount\":150.00}");
        String sig = hmacUtil.calculateHmac(payload, TEST_SECRET);

        assertTrue(hmacUtil.verifyHmac(sig, payload, TEST_SECRET));
    }

    @Test
    void rejectsTamperedBodyOrWrongSignature() throws Exception {
        String original = hmacUtil.buildCanonicalPayload("1700000000", "nonce-123", "{\"amount\":150.00}");
        String tampered = hmacUtil.buildCanonicalPayload("1700000000", "nonce-123", "{\"amount\":1500.00}");
        String sig = hmacUtil.calculateHmac(original, TEST_SECRET);

        assertFalse(hmacUtil.verifyHmac(sig, tampered, TEST_SECRET));
        assertFalse(hmacUtil.verifyHmac(sig + "x", original, TEST_SECRET));
        assertFalse(hmacUtil.verifyHmac(sig, original, "different-secret"));
    }

    @Test
    void rejectsMissingOrBlankSignatureAndSecret() throws Exception {
        assertFalse(hmacUtil.verifyHmac(null, "data", TEST_SECRET));
        assertFalse(hmacUtil.verifyHmac("  ", "data", TEST_SECRET));
        assertFalse(hmacUtil.verifyHmac("sig", "data", ""));
    }
}
