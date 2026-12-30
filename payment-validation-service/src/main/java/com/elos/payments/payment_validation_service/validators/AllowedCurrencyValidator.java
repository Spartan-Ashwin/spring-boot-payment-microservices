package com.elos.payments.payment_validation_service.validators;

import com.elos.payments.payment_validation_service.config.CacheInitializer;
import com.elos.payments.payment_validation_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_validation_service.exception.ValidationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component("allowedCurrencyValidator")
public class AllowedCurrencyValidator implements Validator {

    public static final String RULE_NAME = "allowedCurrencyValidator";

    private final Set<String> defaultAllowedCurrencies;
    private final StringRedisTemplate redisTemplate;

    @Autowired
    public AllowedCurrencyValidator(
            @Value("${payment.validation.allowed-currencies:USD,EUR,GBP,DKK,INR}") String defaultAllowedCurrencies,
            StringRedisTemplate redisTemplate) {
        this.defaultAllowedCurrencies = parseCurrencies(defaultAllowedCurrencies);
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void validate(PaymentRequestDTO paymentRequest) {
        String currency = paymentRequest.getCurrency();
        if (currency == null || currency.isBlank()) {
            throw new ValidationException("MISSING_CURRENCY", "Currency is required.");
        }
        Set<String> allowed = resolveAllowedCurrencies();
        String normalized = currency.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new ValidationException("UNSUPPORTED_CURRENCY", "Currency '" + normalized + "' is not allowed. Allowed: " + allowed);
        }
    }

    private Set<String> resolveAllowedCurrencies() {
        Object raw = redisTemplate.opsForHash().get(CacheInitializer.RULE_CONFIG_KEY, RULE_NAME);
        if (raw == null) {
            return defaultAllowedCurrencies;
        }
        Set<String> parsed = parseCurrencies(raw.toString());
        return parsed.isEmpty() ? defaultAllowedCurrencies : parsed;
    }

    private Set<String> parseCurrencies(String csv) {
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> s.toUpperCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public String getRuleName() {
        return RULE_NAME;
    }
}
