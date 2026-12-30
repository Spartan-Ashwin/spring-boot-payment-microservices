package com.elos.payments.trustly_provider_service.document;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Document(collection = "api_logs")
@Data
public class TrustlyApiLog {
    @Id
    private String id;
    private String transactionReferenceId;
    private String operation;
    private String traceId;
    private long latencyMs;
    private String requestPayload;
    private String responsePayload;
    private Instant timestamp = Instant.now();
}
