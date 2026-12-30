package com.elos.payments.payment_validation_service.config;

import com.elos.payments.payment_validation_service.entity.ValidationRule;
import com.elos.payments.payment_validation_service.repository.ValidationRuleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class CacheInitializer implements ApplicationRunner {
    private static final Logger logger = LoggerFactory.getLogger(CacheInitializer.class);
    public static final String ACTIVE_RULES_KEY = "ACTIVE_VALIDATION_RULES";
    public static final String RULE_CONFIG_KEY = "VALIDATION_RULE_CONFIG";

    @Autowired
    private ValidationRuleRepository ruleRepository;
    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    @Override
    public void run(ApplicationArguments args) {
        refreshCache();
    }

    public void refreshCache() {
        logger.info("Refreshing validation rules cache...");
        redisTemplate.delete(ACTIVE_RULES_KEY);
        redisTemplate.delete(RULE_CONFIG_KEY);

        List<ValidationRule> activeRules = ruleRepository.findByIsActiveTrue();
        if (!activeRules.isEmpty()) {
            List<String> ruleNames = activeRules.stream().map(ValidationRule::getRuleName).toList();
            redisTemplate.opsForList().rightPushAll(ACTIVE_RULES_KEY, ruleNames);

            Map<String, String> configs = new HashMap<>();
            for (ValidationRule rule : activeRules) {
                if (rule.getConfigValue() != null && !rule.getConfigValue().isBlank()) {
                    configs.put(rule.getRuleName(), rule.getConfigValue().trim());
                }
            }
            if (!configs.isEmpty()) {
                redisTemplate.opsForHash().putAll(RULE_CONFIG_KEY, configs);
            }
            logger.info("Loaded {} active validation rules into Redis cache.", ruleNames.size());
        } else {
            logger.warn("No active validation rules found in the database.");
        }
    }
}
