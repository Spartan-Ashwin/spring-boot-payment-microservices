package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.entity.TransactionStatusHistory;
import com.elos.payments.payment_processing_service.exception.IdempotencyConflictException;
import com.elos.payments.payment_processing_service.exception.TransactionNotFoundException;
import com.elos.payments.payment_processing_service.repository.TransactionRepository;
import com.elos.payments.payment_processing_service.repository.TransactionStatusHistoryRepository;
import com.elos.payments.payment_processing_service.util.RequestHashUtil;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

@Service
public class PaymentProcessingService {

    private final TransactionRepository transactionRepository;
    private final TransactionStatusHistoryRepository historyRepository;
    private final PaymentStateMachine stateMachine;

    public PaymentProcessingService(
            TransactionRepository transactionRepository,
            TransactionStatusHistoryRepository historyRepository,
            PaymentStateMachine stateMachine) {
        this.transactionRepository = transactionRepository;
        this.historyRepository = historyRepository;
        this.stateMachine = stateMachine;
    }

    @Transactional
    public CreateOrReplayResult createOrReplay(PaymentRequestDTO request, String idempotencyKeyHeader, String traceId) {
        if (request.getMerchantTransactionId() == null || request.getMerchantTransactionId().isBlank()) {
            throw new IllegalArgumentException("merchantTransactionId is required.");
        }
        if (request.getUser() == null || request.getUser().getEmail() == null || request.getUser().getEmail().isBlank()) {
            throw new IllegalArgumentException("user.email is required.");
        }
        if (request.getAmount() == null || request.getAmount().signum() <= 0) {
            throw new IllegalArgumentException("amount must be greater than zero.");
        }
        if (request.getCurrency() == null || request.getCurrency().isBlank()) {
            throw new IllegalArgumentException("currency is required.");
        }

        String merchantTxId = request.getMerchantTransactionId().trim();
        String idempotencyKey = (idempotencyKeyHeader != null && !idempotencyKeyHeader.isBlank())
                ? idempotencyKeyHeader.trim()
                : merchantTxId;
        String requestHash = RequestHashUtil.sha256(request);

        Optional<Transaction> existingByKey = transactionRepository.findByIdempotencyKey(idempotencyKey);
        if (existingByKey.isPresent()) {
            return resolveExisting(existingByKey.get(), requestHash, "Idempotency-Key");
        }

        Optional<Transaction> existingByMerchantId = transactionRepository.findByMerchantTransactionId(merchantTxId);
        if (existingByMerchantId.isPresent()) {
            return resolveExisting(existingByMerchantId.get(), requestHash, "merchantTransactionId");
        }

        Instant now = Instant.now();
        Transaction tx = new Transaction();
        tx.setMerchantTransactionId(merchantTxId);
        tx.setTransactionReferenceId(UUID.randomUUID().toString());
        tx.setIdempotencyKey(idempotencyKey);
        tx.setRequestHash(requestHash);
        tx.setAmount(request.getAmount());
        tx.setCurrency(request.getCurrency().trim().toUpperCase(Locale.ROOT));
        tx.setEmail(request.getUser().getEmail().trim().toLowerCase(Locale.ROOT));
        tx.setStatus(PaymentStatus.CREATED);
        tx.setTraceId(traceId);
        tx.setCreatedDate(now);
        tx.setUpdatedAt(now);

        try {
            Transaction saved = transactionRepository.saveAndFlush(tx);
            historyRepository.save(new TransactionStatusHistory(
                    saved.getTransactionReferenceId(),
                    null,
                    PaymentStatus.CREATED,
                    "Payment created",
                    "processing-service",
                    traceId
            ));
            return new CreateOrReplayResult(saved, false);
        } catch (DataIntegrityViolationException ex) {
            Transaction existing = transactionRepository.findByIdempotencyKey(idempotencyKey)
                    .or(() -> transactionRepository.findByMerchantTransactionId(merchantTxId))
                    .orElseThrow(() -> ex);
            return resolveExisting(existing, requestHash, "concurrent-key");
        }
    }

    @Transactional
    public Transaction transitionStatus(
            String transactionReferenceId,
            PaymentStatus targetStatus,
            String reason,
            String changedBy,
            String traceId,
            String providerReferenceId,
            String redirectUrl) {
        Transaction tx = transactionRepository.findByTransactionReferenceId(transactionReferenceId)
                .orElseThrow(() -> new TransactionNotFoundException(
                        "Transaction not found for ID: " + transactionReferenceId
                ));

        PaymentStatus previous = tx.getStatus();
        stateMachine.assertTransition(previous, targetStatus);

        tx.setStatus(targetStatus);
        tx.setUpdatedAt(Instant.now());
        if (providerReferenceId != null && !providerReferenceId.isBlank()) {
            tx.setProviderReferenceId(providerReferenceId);
        }
        if (redirectUrl != null && !redirectUrl.isBlank()) {
            tx.setRedirectUrl(redirectUrl);
        }
        Transaction saved = transactionRepository.save(tx);

        historyRepository.save(new TransactionStatusHistory(
                saved.getTransactionReferenceId(),
                previous,
                targetStatus,
                reason,
                changedBy,
                traceId != null ? traceId : saved.getTraceId()
        ));
        return saved;
    }

    @Transactional(readOnly = true)
    public Page<Transaction> listPayments(PaymentStatus status, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        PageRequest pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdDate"));
        return status == null
                ? transactionRepository.findAll(pageable)
                : transactionRepository.findByStatus(status, pageable);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getPaymentDetail(String transactionReferenceId) {
        Transaction tx = transactionRepository.findByTransactionReferenceId(transactionReferenceId)
                .orElseThrow(() -> new TransactionNotFoundException(
                        "Transaction not found for ID: " + transactionReferenceId
                ));
        List<TransactionStatusHistory> history =
                historyRepository.findByTransactionReferenceIdOrderByCreatedAtAscIdAsc(transactionReferenceId);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("transaction", tx);
        body.put("allowedNextStatuses", stateMachine.allowedNextStates(tx.getStatus()));
        body.put("history", history);
        return body;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getSummary() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (PaymentStatus status : PaymentStatus.values()) {
            counts.put(status.name(), transactionRepository.countByStatus(status));
        }

        Long oldestPendingAgeSeconds = transactionRepository
                .findFirstByStatusOrderByCreatedDateAsc(PaymentStatus.PENDING)
                .map(tx -> Math.max(0L, Duration.between(tx.getCreatedDate(), Instant.now()).getSeconds()))
                .orElse(null);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("countsByStatus", counts);
        summary.put("oldestPendingAgeSeconds", oldestPendingAgeSeconds);
        return summary;
    }

    private CreateOrReplayResult resolveExisting(Transaction existing, String requestHash, String keySource) {
        if (existing.getRequestHash().equals(requestHash)) {
            return new CreateOrReplayResult(existing, true);
        }
        throw new IdempotencyConflictException(
                "Duplicate " + keySource + " with a different request payload."
        );
    }

    public record CreateOrReplayResult(Transaction transaction, boolean replayed) {
    }
}
