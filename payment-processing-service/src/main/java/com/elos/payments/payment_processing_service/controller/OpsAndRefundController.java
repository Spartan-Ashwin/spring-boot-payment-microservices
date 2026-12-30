package com.elos.payments.payment_processing_service.controller;

import com.elos.payments.payment_processing_service.entity.PaymentOutboxEvent;
import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.RefundRecord;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.filter.TraceIdFilter;
import com.elos.payments.payment_processing_service.repository.*;
import com.elos.payments.payment_processing_service.service.*;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@RestController
public class OpsAndRefundController {

    private final PaymentProcessingService processingService;
    private final LedgerService ledgerService;
    private final RefundService refundService;
    private final PaymentOutboxPublisher outboxPublisher;
    private final PaymentOutboxEventRepository outboxRepository;
    private final PaymentNotificationConsumer consumer;
    private final NotificationRecordRepository notificationRepository;
    private final PaymentReconciliationJob reconciliationJob;
    private final ProviderCircuitBreaker circuitBreaker;
    private final TransactionRepository transactionRepository;
    private final TransactionStatusHistoryRepository historyRepository;
    private final LedgerEntryRepository ledgerRepository;
    private final RefundRecordRepository refundRepository;
    private final boolean demoMode;

    public OpsAndRefundController(
            PaymentProcessingService processingService,
            LedgerService ledgerService,
            RefundService refundService,
            PaymentOutboxPublisher outboxPublisher,
            PaymentOutboxEventRepository outboxRepository,
            PaymentNotificationConsumer consumer,
            NotificationRecordRepository notificationRepository,
            PaymentReconciliationJob reconciliationJob,
            ProviderCircuitBreaker circuitBreaker,
            TransactionRepository transactionRepository,
            TransactionStatusHistoryRepository historyRepository,
            LedgerEntryRepository ledgerRepository,
            RefundRecordRepository refundRepository,
            @Value("${demo.mode:false}") boolean demoMode) {
        this.processingService = processingService;
        this.ledgerService = ledgerService;
        this.refundService = refundService;
        this.outboxPublisher = outboxPublisher;
        this.outboxRepository = outboxRepository;
        this.consumer = consumer;
        this.notificationRepository = notificationRepository;
        this.reconciliationJob = reconciliationJob;
        this.circuitBreaker = circuitBreaker;
        this.transactionRepository = transactionRepository;
        this.historyRepository = historyRepository;
        this.ledgerRepository = ledgerRepository;
        this.refundRepository = refundRepository;
        this.demoMode = demoMode;
    }

    @PostMapping("/api/payments/{ref}/refund")
    public ResponseEntity<RefundRecord> refund(
            @PathVariable String ref,
            @RequestHeader("Idempotency-Key") String idempotencyKey) {
        String traceId = MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY);
        return ResponseEntity.ok(refundService.refund(ref, idempotencyKey, traceId));
    }

    @GetMapping("/api/payments/{ref}/ledger")
    public ResponseEntity<LedgerService.LedgerSummary> getLedger(@PathVariable String ref) {
        return ResponseEntity.ok(ledgerService.summarize(ref));
    }

    @GetMapping("/api/admin/outbox")
    public ResponseEntity<Map<String, Object>> outboxSummary() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("paused", outboxPublisher.isPaused());
        body.put("pending", outboxRepository.countByStatus(PaymentOutboxEvent.OutboxStatus.PENDING));
        body.put("published", outboxRepository.countByStatus(PaymentOutboxEvent.OutboxStatus.PUBLISHED));
        body.put("failed", outboxRepository.countByStatus(PaymentOutboxEvent.OutboxStatus.FAILED));
        body.put("recent", outboxRepository.findTop50ByOrderByIdDesc());
        return ResponseEntity.ok(body);
    }

    @PostMapping("/api/admin/outbox/toggle")
    public ResponseEntity<Map<String, Object>> toggleOutbox(@RequestParam boolean paused) {
        if (!demoMode) return demoDisabled();
        outboxPublisher.setPaused(paused);
        return ResponseEntity.ok(Map.of("paused", outboxPublisher.isPaused()));
    }

    @GetMapping("/api/admin/messaging")
    public ResponseEntity<Map<String, Object>> messagingStatus() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("consumerPaused", consumer.isPaused());
        body.put("failNextCount", consumer.getFailNextCount());
        body.put("dlqDepth", consumer.getDlqMessages().size());
        body.put("dlqMessages", consumer.getDlqMessages());
        body.put("notifications", notificationRepository.findTop50ByOrderByIdDesc());
        return ResponseEntity.ok(body);
    }

    @PostMapping("/api/admin/consumer/toggle")
    public ResponseEntity<Map<String, Object>> toggleConsumer(@RequestParam boolean paused) {
        if (!demoMode) return demoDisabled();
        consumer.setPaused(paused);
        return ResponseEntity.ok(Map.of("consumerPaused", consumer.isPaused()));
    }

    @PostMapping("/api/admin/consumer/fail-next")
    public ResponseEntity<Map<String, Object>> failNext(@RequestParam int count) {
        if (!demoMode) return demoDisabled();
        consumer.setFailNextCount(count);
        return ResponseEntity.ok(Map.of("failNextCount", consumer.getFailNextCount()));
    }

    @PostMapping("/api/admin/dlq/replay")
    public ResponseEntity<Map<String, Object>> replayDlq(@RequestParam(defaultValue = "0") int index) {
        if (!demoMode) return demoDisabled();
        consumer.replayDlqMessage(index);
        return ResponseEntity.ok(Map.of("replayed", true, "remainingDlq", consumer.getDlqMessages().size()));
    }

    @PostMapping("/api/admin/reconcile-now")
    public ResponseEntity<Map<String, Object>> reconcileNow(
            @RequestParam(defaultValue = "0") long timeoutSeconds) {
        return ResponseEntity.ok(reconciliationJob.reconcileStuckPending(timeoutSeconds));
    }

    @GetMapping("/api/admin/circuit-breaker")
    public ResponseEntity<Map<String, Object>> circuitBreakerState() {
        return ResponseEntity.ok(circuitBreaker.snapshot());
    }

    @PostMapping("/api/admin/demo/reset")
    public ResponseEntity<Map<String, Object>> resetDemo() {
        if (!demoMode) return demoDisabled();
        notificationRepository.deleteAll();
        outboxRepository.deleteAll();
        ledgerRepository.deleteAll();
        refundRepository.deleteAll();
        historyRepository.deleteAll();
        transactionRepository.deleteAll();
        consumer.setFailNextCount(0);
        consumer.setPaused(false);
        outboxPublisher.setPaused(false);
        circuitBreaker.recordSuccess();
        return ResponseEntity.ok(Map.of("reset", true));
    }

    private ResponseEntity<Map<String, Object>> demoDisabled() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("code", "DEMO_MODE_DISABLED", "error", "Enable DEMO_MODE=true to use demo controls."));
    }
}
