package com.elos.payments.payment_processing_service.controller;

import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.filter.TraceIdFilter;
import com.elos.payments.payment_processing_service.service.LedgerService;
import com.elos.payments.payment_processing_service.service.PaymentOutboxPublisher;
import com.elos.payments.payment_processing_service.service.PaymentProcessingService;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Locale;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final PaymentProcessingService processingService;
    private final LedgerService ledgerService;
    private final PaymentOutboxPublisher outboxPublisher;

    public AdminController(
            PaymentProcessingService processingService,
            LedgerService ledgerService,
            PaymentOutboxPublisher outboxPublisher) {
        this.processingService = processingService;
        this.ledgerService = ledgerService;
        this.outboxPublisher = outboxPublisher;
    }

    @PostMapping("/update-status")
    public ResponseEntity<String> updateStatus(
            @RequestParam String transactionReferenceId,
            @RequestParam String newStatus,
            @RequestParam(defaultValue = "Manual admin status update") String reason) {
        PaymentStatus target;
        try {
            target = PaymentStatus.valueOf(newStatus.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body("Unknown payment status: " + newStatus);
        }

        String traceId = MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY);
        Transaction tx = processingService.transitionStatus(
                transactionReferenceId,
                target,
                reason,
                "admin-api",
                traceId,
                null,
                null
        );
        if (target == PaymentStatus.APPROVED) {
            ledgerService.postApproval(tx.getTransactionReferenceId(), tx.getAmount(), tx.getCurrency());
        }
        outboxPublisher.enqueue(
                tx.getTransactionReferenceId(),
                tx.getStatus().name(),
                "Payment status has been updated to " + tx.getStatus().name()
        );

        return ResponseEntity.ok(
                "Transaction " + transactionReferenceId + " status updated to " + tx.getStatus().name() + " and queued via outbox."
        );
    }
}
