package com.elos.payments.payment_validation_service.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class PaymentRequestDTO {
    private String merchantTransactionId;
    private UserDTO user;
    private BigDecimal amount;
    private String currency;
}
