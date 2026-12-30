package com.elos.payments.payment_validation_service.validators;

import com.elos.payments.payment_validation_service.config.CacheInitializer;
import com.elos.payments.payment_validation_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_validation_service.exception.ThresholdExceededException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Atomic per-email rate limiter backed by a Redis Lua INCR + conditional EXPIRE script.
 * Eliminates the count-then-insert race present in non-atomic DB checks.
 */
@Component("paymentAttemptThresholdValidator")
public class ThresholdValidator implements Validator {

    public static final String RULE_NAME = "paymentAttemptThresholdValidator";
    private static final String KEY_PREFIX = "validation:attempts:";

    private static final DefaultRedisScript<Long> INCR_WITH_EXPIRE_SCRIPT = new DefaultRedisScript<>(
            "local current = redis.call('INCR', KEYS[1]) " +
                    "if current == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end " +
                    "return current",
            Long.class
    );

    private final int defaultThresholdHours;
    private final int defaultThresholdAttempts;
    private final StringRedisTemplate redisTemplate;

    @Autowired
    public ThresholdValidator(
            @Value("${payment.validation.threshold.hours:1}") int defaultThresholdHours,
            @Value("${payment.validation.threshold.attempts:5}") int defaultThresholdAttempts,
            StringRedisTemplate redisTemplate) {
        this.defaultThresholdHours = defaultThresholdHours;
        this.defaultThresholdAttempts = defaultThresholdAttempts;
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void validate(PaymentRequestDTO paymentRequest) {
        String email = paymentRequest.getUser().getEmail().trim().toLowerCase(Locale.ROOT);
        int maxAttempts = resolveMaxAttempts();
        long windowSeconds = (long) defaultThresholdHours * 3600L;

        String key = KEY_PREFIX + email;
        Long count = redisTemplate.execute(
                INCR_WITH_EXPIRE_SCRIPT,
                List.of(key),
                String.valueOf(windowSeconds)
        );

        if (count != null && count > maxAttempts) {
            throw new ThresholdExceededException(
                    "Payment attempt limit exceeded (" + maxAttempts + " per " + defaultThresholdHours + "h)."
            );
        }
    }

    private int resolveMaxAttempts() {
        Object raw = redisTemplate.opsForHash().get(CacheInitializer.RULE_CONFIG_KEY, RULE_NAME);
        if (raw == null) {
            return defaultThresholdAttempts;
        }
        try {
            return Integer.parseInt(raw.toString().trim());
        } catch (NumberFormatException ex) {
            return defaultThresholdAttempts;
        }
    }

    @Override
    public String getRuleName() {
        return RULE_NAME;
    }
}
