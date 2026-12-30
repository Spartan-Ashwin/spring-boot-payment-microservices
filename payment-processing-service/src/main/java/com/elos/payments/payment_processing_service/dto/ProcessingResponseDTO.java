package com.elos.payments.payment_processing_service.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProcessingResponseDTO {
    private String transactionReferenceId;
    private String status;
    private String message;
    private Object providerResponse;
    private boolean replayed;

    public ProcessingResponseDTO(String transactionReferenceId, String status, String message, Object providerResponse) {
        this(transactionReferenceId, status, message, providerResponse, false);
    }
}
