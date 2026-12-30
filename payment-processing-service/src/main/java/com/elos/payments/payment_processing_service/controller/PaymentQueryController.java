package com.elos.payments.payment_processing_service.controller;

import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.service.PaymentProcessingService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/payments")
public class PaymentQueryController {

    private final PaymentProcessingService processingService;

    public PaymentQueryController(PaymentProcessingService processingService) {
        this.processingService = processingService;
    }

    @GetMapping
    public ResponseEntity<Page<Transaction>> listPayments(
            @RequestParam(required = false) PaymentStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(processingService.listPayments(status, page, size));
    }

    @GetMapping("/summary")
    public ResponseEntity<Map<String, Object>> getSummary() {
        return ResponseEntity.ok(processingService.getSummary());
    }

    @GetMapping("/{transactionReferenceId}")
    public ResponseEntity<Map<String, Object>> getPayment(@PathVariable String transactionReferenceId) {
        return ResponseEntity.ok(processingService.getPaymentDetail(transactionReferenceId));
    }
}
