package com.elos.payments.payment_processing_service.controller;

import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.filter.TraceIdFilter;
import com.elos.payments.payment_processing_service.service.LedgerService;
import com.elos.payments.payment_processing_service.service.PaymentOutboxPublisher;
import com.elos.payments.payment_processing_service.service.PaymentProcessingService;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/webhooks")
public class ProviderWebhookController {

    private final PaymentProcessingService processingService;
    private final LedgerService ledgerService;
    private final PaymentOutboxPublisher outboxPublisher;
    private final String webhookSecret;

    public ProviderWebhookController(
            PaymentProcessingService processingService,
            LedgerService ledgerService,
            PaymentOutboxPublisher outboxPublisher,
            @Value("${provider.webhook.secret:${CLIENT_HMAC_SECRET}}") String webhookSecret) {
        this.processingService = processingService;
        this.ledgerService = ledgerService;
        this.outboxPublisher = outboxPublisher;
        this.webhookSecret = webhookSecret;
    }

    @PostMapping(value = "/provider", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> handleProviderWebhook(
            @RequestHeader(value = "X-Webhook-Signature", required = false) String signature,
            @RequestBody String rawBody,
            @RequestParam String transactionReferenceId,
            @RequestParam String status) {
        if (signature == null || signature.isBlank() || !verifySignature(rawBody, signature)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("code", "INVALID_WEBHOOK_SIGNATURE", "error", "Webhook signature verification failed."));
        }

        PaymentStatus target = PaymentStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        String traceId = MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY);
        Transaction tx = processingService.transitionStatus(
                transactionReferenceId,
                target,
                "Signed provider webhook callback",
                "provider-webhook",
                traceId,
                null,
                null
        );
        if (target == PaymentStatus.APPROVED) {
            ledgerService.postApproval(tx.getTransactionReferenceId(), tx.getAmount(), tx.getCurrency());
        }
        outboxPublisher.enqueue(tx.getTransactionReferenceId(), target.name(),
                "Provider webhook moved payment to " + target.name());

        return ResponseEntity.ok(Map.of(
                "transactionReferenceId", tx.getTransactionReferenceId(),
                "status", tx.getStatus().name()
        ));
    }

    private boolean verifySignature(String data, String provided) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    provided.getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception ex) {
            return false;
        }
    }
}
