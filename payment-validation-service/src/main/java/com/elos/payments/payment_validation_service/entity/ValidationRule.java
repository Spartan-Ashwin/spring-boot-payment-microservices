package com.elos.payments.payment_validation_service.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Entity
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ValidationRule {
    @Id
    private String ruleName; // e.g., "paymentAttemptThresholdValidator"
    private boolean isActive;
    private String configValue; // e.g., "5" or "50000.00" or "USD,EUR,GBP,DKK,INR"
    private String description;
}
