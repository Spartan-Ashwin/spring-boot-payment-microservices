package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.RefundRecord;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.exception.TransactionNotFoundException;
import com.elos.payments.payment_processing_service.repository.RefundRecordRepository;
import com.elos.payments.payment_processing_service.repository.TransactionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);
    private static final int MAX_RETRIES = 2;

    private final TransactionRepository transactionRepository;
    private final RefundRecordRepository refundRepository;
    private final PaymentProcessingService processingService;
    private final LedgerService ledgerService;
    private final PaymentOutboxPublisher outboxPublisher;
    private final WebClient providerClient;

    public RefundService(
            TransactionRepository transactionRepository,
            RefundRecordRepository refundRepository,
            PaymentProcessingService processingService,
            LedgerService ledgerService,
            PaymentOutboxPublisher outboxPublisher,
            @Value("${trustly.provider.url}") String providerUrl,
            @Value("${payment.provider.read-timeout-ms:2500}") long readTimeoutMs) {
        this.transactionRepository = transactionRepository;
        this.refundRepository = refundRepository;
        this.processingService = processingService;
        this.ledgerService = ledgerService;
        this.outboxPublisher = outboxPublisher;
        HttpClient httpClient = HttpClient.create().responseTimeout(Duration.ofMillis(readTimeoutMs));
        this.providerClient = WebClient.builder()
                .baseUrl(providerUrl)
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .build();
    }

    public RefundRecord refund(String txRef, String idempotencyKey, String traceId) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header is required for refunds.");
        }
        String key = idempotencyKey.trim();

        Optional<RefundRecord> existingByKey = refundRepository.findByIdempotencyKey(key);
        if (existingByKey.isPresent() && existingByKey.get().getStatus() == RefundRecord.RefundStatus.COMPLETED) {
            return existingByKey.get();
        }

        Transaction tx = transactionRepository.findByTransactionReferenceId(txRef)
                .orElseThrow(() -> new TransactionNotFoundException("Transaction not found: " + txRef));

        if (tx.getStatus() == PaymentStatus.REFUNDED) {
            return refundRepository.findByTransactionReferenceId(txRef)
                    .orElseThrow(() -> new IllegalStateException("Refunded transaction missing refund record: " + txRef));
        }

        if (tx.getStatus() != PaymentStatus.APPROVED) {
            throw new com.elos.payments.payment_processing_service.exception.InvalidStateTransitionException(
                    "Refund requires APPROVED transaction; current status is " + tx.getStatus()
            );
        }

        RefundRecord record = existingByKey.orElseGet(() -> createPendingRefund(tx, key));
        String lastError = null;

        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            record.setAttempts(record.getAttempts() + 1);
            record.setUpdatedAt(Instant.now());
            try {
                JsonNode response = providerClient.post()
                        .uri("/api/provider/trustly/refund")
                        .header("Idempotency-Key", key)
                        .header("X-Trace-Id", traceId == null ? "" : traceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(Map.of(
                                "transactionReferenceId", txRef,
                                "providerReferenceId", tx.getProviderReferenceId() == null ? "" : tx.getProviderReferenceId(),
                                "amount", tx.getAmount(),
                                "currency", tx.getCurrency()
                        ))
                        .retrieve()
                        .bodyToMono(JsonNode.class)
                        .block();

                String providerRefundId = response != null ? response.path("refundId").asText("") : "";
                return finalizeRefund(record, tx, providerRefundId, traceId);
            } catch (Exception ex) {
                lastError = ex.getMessage();
                log.warn("Refund attempt {}/{} failed for txRef={} key={}: {}",
                        attempt, MAX_RETRIES, txRef, key, lastError);
            }
        }

        record.setStatus(RefundRecord.RefundStatus.MANUAL_REVIEW);
        record.setLastError(lastError);
        record.setUpdatedAt(Instant.now());
        return refundRepository.save(record);
    }

    @Transactional
    protected RefundRecord createPendingRefund(Transaction tx, String key) {
        RefundRecord r = new RefundRecord();
        r.setTransactionReferenceId(tx.getTransactionReferenceId());
        r.setIdempotencyKey(key);
        r.setAmount(tx.getAmount());
        r.setCurrency(tx.getCurrency());
        r.setStatus(RefundRecord.RefundStatus.PENDING);
        r.setAttempts(0);
        return refundRepository.saveAndFlush(r);
    }

    @Transactional
    protected RefundRecord finalizeRefund(RefundRecord record, Transaction tx, String providerRefundId, String traceId) {
        record.setProviderRefundId(providerRefundId);
        record.setStatus(RefundRecord.RefundStatus.COMPLETED);
        record.setLastError(null);
        record.setUpdatedAt(Instant.now());
        RefundRecord saved = refundRepository.save(record);

        ledgerService.postRefund(tx.getTransactionReferenceId(), record.getIdempotencyKey(), tx.getAmount(), tx.getCurrency());
        processingService.transitionStatus(
                tx.getTransactionReferenceId(),
                PaymentStatus.REFUNDED,
                "Refund completed (" + providerRefundId + ")",
                "refund-service",
                traceId,
                null,
                null
        );
        outboxPublisher.enqueue(tx.getTransactionReferenceId(), PaymentStatus.REFUNDED.name(),
                "Payment refunded: " + providerRefundId);
        return saved;
    }
}
