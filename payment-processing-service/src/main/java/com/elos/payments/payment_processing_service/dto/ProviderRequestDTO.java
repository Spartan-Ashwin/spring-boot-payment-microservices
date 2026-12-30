package com.elos.payments.payment_processing_service.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class ProviderRequestDTO {
    private String transactionReferenceId;
    private BigDecimal amount;
    private String currency;
    private String customerEmail;
}
