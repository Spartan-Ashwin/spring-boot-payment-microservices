package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.repository.TransactionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class PaymentReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconciliationJob.class);

    private final TransactionRepository transactionRepository;
    private final PaymentProcessingService processingService;
    private final LedgerService ledgerService;
    private final PaymentOutboxPublisher outboxPublisher;
    private final WebClient providerClient;
    private final long pendingTimeoutSeconds;

    public PaymentReconciliationJob(
            TransactionRepository transactionRepository,
            PaymentProcessingService processingService,
            LedgerService ledgerService,
            PaymentOutboxPublisher outboxPublisher,
            @Value("${trustly.provider.url}") String providerUrl,
            @Value("${payment.reconcile.pending-timeout-seconds:60}") long pendingTimeoutSeconds) {
        this.transactionRepository = transactionRepository;
        this.processingService = processingService;
        this.ledgerService = ledgerService;
        this.outboxPublisher = outboxPublisher;
        this.providerClient = WebClient.create(providerUrl);
        this.pendingTimeoutSeconds = pendingTimeoutSeconds;
    }

    @Scheduled(fixedDelay = 30000)
    public void scheduledReconcile() {
        reconcileStuckPending(pendingTimeoutSeconds);
    }

    public Map<String, Object> reconcileStuckPending(long timeoutSeconds) {
        Instant cutoff = Instant.now().minusSeconds(Math.max(0, timeoutSeconds));
        Page<Transaction> pending = transactionRepository.findByStatus(PaymentStatus.PENDING, PageRequest.of(0, 50));

        int checked = 0;
        int expired = 0;
        int approved = 0;
        int failed = 0;

        for (Transaction tx : pending.getContent()) {
            if (tx.getCreatedDate().isAfter(cutoff)) {
                continue;
            }
            checked++;
            String providerStatus = fetchProviderStatus(tx.getProviderReferenceId());
            if ("APPROVED".equalsIgnoreCase(providerStatus) || "SUCCESS".equalsIgnoreCase(providerStatus)) {
                processingService.transitionStatus(tx.getTransactionReferenceId(), PaymentStatus.APPROVED,
                        "Reconciled from provider status", "reconciler", tx.getTraceId(), null, null);
                ledgerService.postApproval(tx.getTransactionReferenceId(), tx.getAmount(), tx.getCurrency());
                outboxPublisher.enqueue(tx.getTransactionReferenceId(), PaymentStatus.APPROVED.name(),
                        "Payment approved via reconciliation");
                approved++;
            } else if ("FAILED".equalsIgnoreCase(providerStatus) || "DECLINED".equalsIgnoreCase(providerStatus)) {
                processingService.transitionStatus(tx.getTransactionReferenceId(), PaymentStatus.FAILED,
                        "Reconciled decline from provider", "reconciler", tx.getTraceId(), null, null);
                outboxPublisher.enqueue(tx.getTransactionReferenceId(), PaymentStatus.FAILED.name(),
                        "Payment failed via reconciliation");
                failed++;
            } else {
                long ageSec = Duration.between(tx.getCreatedDate(), Instant.now()).getSeconds();
                processingService.transitionStatus(tx.getTransactionReferenceId(), PaymentStatus.EXPIRED,
                        "Stuck in PENDING for " + ageSec + "s", "reconciler", tx.getTraceId(), null, null);
                outboxPublisher.enqueue(tx.getTransactionReferenceId(), PaymentStatus.EXPIRED.name(),
                        "Payment expired via reconciliation");
                expired++;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checked", checked);
        result.put("approved", approved);
        result.put("failed", failed);
        result.put("expired", expired);
        return result;
    }

    private String fetchProviderStatus(String providerRef) {
        if (providerRef == null || providerRef.isBlank()) {
            return "UNKNOWN";
        }
        try {
            JsonNode node = providerClient.get()
                    .uri("/api/provider/trustly/status/{ref}", providerRef)
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block(Duration.ofSeconds(2));
            return node != null ? node.path("status").asText("UNKNOWN") : "UNKNOWN";
        } catch (Exception ex) {
            log.warn("Provider status lookup failed for {}: {}", providerRef, ex.getMessage());
            return "UNKNOWN";
        }
    }
}
