package com.elos.payments.payment_validation_service.validators;

import com.elos.payments.payment_validation_service.config.CacheInitializer;
import com.elos.payments.payment_validation_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_validation_service.exception.ValidationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Component("maxAmountValidator")
public class MaxAmountValidator implements Validator {

    public static final String RULE_NAME = "maxAmountValidator";

    private final BigDecimal defaultMaxAmount;
    private final StringRedisTemplate redisTemplate;

    @Autowired
    public MaxAmountValidator(
            @Value("${payment.validation.max-amount:50000.00}") BigDecimal defaultMaxAmount,
            StringRedisTemplate redisTemplate) {
        this.defaultMaxAmount = defaultMaxAmount;
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void validate(PaymentRequestDTO paymentRequest) {
        BigDecimal amount = paymentRequest.getAmount();
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ValidationException("INVALID_AMOUNT", "Payment amount must be greater than zero.");
        }
        BigDecimal limit = resolveMaxAmount();
        if (amount.compareTo(limit) > 0) {
            throw new ValidationException("MAX_AMOUNT_EXCEEDED", "Payment amount exceeds maximum allowed limit of " + limit + ".");
        }
    }

    private BigDecimal resolveMaxAmount() {
        Object raw = redisTemplate.opsForHash().get(CacheInitializer.RULE_CONFIG_KEY, RULE_NAME);
        if (raw == null) {
            return defaultMaxAmount;
        }
        try {
            return new BigDecimal(raw.toString().trim());
        } catch (NumberFormatException ex) {
            return defaultMaxAmount;
        }
    }

    @Override
    public String getRuleName() {
        return RULE_NAME;
    }
}
