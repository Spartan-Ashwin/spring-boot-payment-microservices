package com.elos.payments.payment_processing_service.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProviderCircuitBreakerTest {

    @Test
    void opensAfterThresholdAndResetsOnSuccess() {
        ProviderCircuitBreaker cb = new ProviderCircuitBreaker();
        assertEquals(ProviderCircuitBreaker.State.CLOSED, cb.getState());
        assertTrue(cb.allowRequest());

        cb.recordFailure();
        cb.recordFailure();
        assertEquals(ProviderCircuitBreaker.State.CLOSED, cb.getState());

        cb.recordFailure();
        assertEquals(ProviderCircuitBreaker.State.OPEN, cb.getState());
        assertFalse(cb.allowRequest());

        cb.recordSuccess();
        assertEquals(ProviderCircuitBreaker.State.CLOSED, cb.getState());
        assertTrue(cb.allowRequest());
    }
}
