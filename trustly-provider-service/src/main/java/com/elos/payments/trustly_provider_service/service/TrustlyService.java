package com.elos.payments.trustly_provider_service.service;

import com.elos.payments.trustly_provider_service.document.TrustlyApiLog;
import com.elos.payments.trustly_provider_service.dto.ProviderRequestDTO;
import com.elos.payments.trustly_provider_service.repository.TrustlyApiLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.util.List;

@Service
public class TrustlyService {

    private static final Logger logger = LoggerFactory.getLogger(TrustlyService.class);

    private final TrustlyApiLogRepository logRepository;
    private final ObjectMapper objectMapper;
    private final WebClient webClient;

    @Autowired
    public TrustlyService(
            TrustlyApiLogRepository logRepository,
            ObjectMapper objectMapper,
            @Value("${mock.trustly.url}") String mockTrustlyUrl) {
        this.logRepository = logRepository;
        this.objectMapper = objectMapper;
        this.webClient = WebClient.create(mockTrustlyUrl);
    }

    public String processTrustlyPayment(ProviderRequestDTO request, String traceId) throws Exception {
        String requestPayload = objectMapper.writeValueAsString(request);
        long start = System.currentTimeMillis();
        TrustlyApiLog logEntry = new TrustlyApiLog();
        logEntry.setTransactionReferenceId(request.getTransactionReferenceId());
        logEntry.setOperation("DEPOSIT");
        logEntry.setTraceId(traceId);
        logEntry.setRequestPayload(requestPayload);

        try {
            String responsePayload = webClient.post()
                    .uri("/deposit")
                    .header("X-Trace-Id", traceId == null ? "" : traceId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(requestPayload)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();

            logEntry.setLatencyMs(System.currentTimeMillis() - start);
            logEntry.setResponsePayload(responsePayload);
            logRepository.save(logEntry);
            return responsePayload;
        } catch (WebClientResponseException ex) {
            logEntry.setLatencyMs(System.currentTimeMillis() - start);
            logEntry.setResponsePayload("ERROR " + ex.getStatusCode().value() + ": " + ex.getResponseBodyAsString());
            logRepository.save(logEntry);
            throw ex;
        }
    }

    public String processRefund(String idempotencyKey, String rawPayload, String txRef, String traceId) {
        long start = System.currentTimeMillis();
        TrustlyApiLog logEntry = new TrustlyApiLog();
        logEntry.setTransactionReferenceId(txRef);
        logEntry.setOperation("REFUND");
        logEntry.setTraceId(traceId);
        logEntry.setRequestPayload(rawPayload);

        try {
            String responsePayload = webClient.post()
                    .uri("/refund")
                    .header("Idempotency-Key", idempotencyKey)
                    .header("X-Trace-Id", traceId == null ? "" : traceId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(rawPayload)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();

            logEntry.setLatencyMs(System.currentTimeMillis() - start);
            logEntry.setResponsePayload(responsePayload);
            logRepository.save(logEntry);
            return responsePayload;
        } catch (Exception ex) {
            logEntry.setLatencyMs(System.currentTimeMillis() - start);
            logEntry.setResponsePayload("ERROR: " + ex.getMessage());
            logRepository.save(logEntry);
            logger.warn("Refund forwarding failed for txRef={} key={}: {}", txRef, idempotencyKey, ex.getMessage());
            throw ex;
        }
    }

    public String fetchProviderStatus(String providerRef) {
        return webClient.get()
                .uri("/status/{ref}", providerRef)
                .retrieve()
                .bodyToMono(String.class)
                .block();
    }

    public List<TrustlyApiLog> getLogs(String transactionReferenceId) {
        return logRepository.findByTransactionReferenceIdOrderByTimestampAsc(transactionReferenceId);
    }
}
