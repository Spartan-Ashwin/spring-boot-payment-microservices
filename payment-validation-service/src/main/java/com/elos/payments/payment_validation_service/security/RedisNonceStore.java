package com.elos.payments.payment_validation_service.security;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class RedisNonceStore implements NonceStore {

    private static final String KEY_PREFIX = "security:hmac:nonce:";

    private final StringRedisTemplate redisTemplate;

    public RedisNonceStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean claimNonce(String nonce, Duration ttl) {
        Boolean stored = redisTemplate.opsForValue().setIfAbsent(KEY_PREFIX + nonce, "1", ttl);
        return Boolean.TRUE.equals(stored);
    }
}
