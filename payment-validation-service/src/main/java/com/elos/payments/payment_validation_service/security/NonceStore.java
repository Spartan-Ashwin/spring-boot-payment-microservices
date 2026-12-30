package com.elos.payments.payment_validation_service.security;

import java.time.Duration;

public interface NonceStore {
    /**
     * Atomically reserves a nonce for the given TTL.
     *
     * @return true if the nonce was newly recorded, false if it was already seen (replay).
     */
    boolean claimNonce(String nonce, Duration ttl);
}
