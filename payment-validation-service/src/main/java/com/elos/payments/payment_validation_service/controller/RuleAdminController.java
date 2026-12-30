package com.elos.payments.payment_validation_service.controller;

import com.elos.payments.payment_validation_service.config.CacheInitializer;
import com.elos.payments.payment_validation_service.entity.ValidationRule;
import com.elos.payments.payment_validation_service.repository.ValidationRuleRepository;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/validate/rules")
public class RuleAdminController {

    private final ValidationRuleRepository ruleRepository;
    private final CacheInitializer cacheInitializer;
    private final RedisTemplate<String, String> redisTemplate;

    public RuleAdminController(
            ValidationRuleRepository ruleRepository,
            CacheInitializer cacheInitializer,
            RedisTemplate<String, String> redisTemplate) {
        this.ruleRepository = ruleRepository;
        this.cacheInitializer = cacheInitializer;
        this.redisTemplate = redisTemplate;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> listRules() {
        List<ValidationRule> rules = ruleRepository.findAll();
        List<String> cachedActive = redisTemplate.opsForList().range(CacheInitializer.ACTIVE_RULES_KEY, 0, -1);
        Map<Object, Object> cachedConfig = redisTemplate.opsForHash().entries(CacheInitializer.RULE_CONFIG_KEY);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rules", rules);
        body.put("cachedActiveRules", cachedActive == null ? List.of() : cachedActive);
        body.put("cachedRuleConfig", cachedConfig);
        return ResponseEntity.ok(body);
    }

    @PutMapping("/{ruleName}")
    public ResponseEntity<ValidationRule> upsertRule(
            @PathVariable String ruleName,
            @RequestBody ValidationRuleUpdateRequest request) {
        ValidationRule rule = ruleRepository.findById(ruleName).orElseGet(() -> {
            ValidationRule created = new ValidationRule();
            created.setRuleName(ruleName);
            return created;
        });
        if (request.active() != null) {
            rule.setActive(request.active());
        }
        if (request.configValue() != null) {
            rule.setConfigValue(request.configValue().trim());
        }
        if (request.description() != null) {
            rule.setDescription(request.description().trim());
        }
        ValidationRule saved = ruleRepository.save(rule);
        cacheInitializer.refreshCache();
        return ResponseEntity.ok(saved);
    }

    public record ValidationRuleUpdateRequest(Boolean active, String configValue, String description) {
    }
}
