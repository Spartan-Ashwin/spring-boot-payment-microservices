package com.elos.payments.trustly_provider_service.dto;


import lombok.Data;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;



import java.math.BigDecimal;

@Data // Creates getters, setters, toString(), etc.
@NoArgsConstructor
@AllArgsConstructor
public class ProviderRequestDTO {
    private String transactionReferenceId;
    private BigDecimal amount;
    private String currency;
    private String customerEmail;
}