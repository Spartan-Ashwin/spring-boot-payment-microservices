package com.elos.payments.mock_trustly_service.controller;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@RestController
public class MockTrustlyController {

    private static final Logger logger = LoggerFactory.getLogger(MockTrustlyController.class);

    public enum FaultMode {
        SUCCESS,
        DECLINE,
        SLOW,
        ERROR_500,
        TIMEOUT,
        RANDOM,
        TIMEOUT_AFTER_APPLY
    }

    private final AtomicReference<FaultMode> mode = new AtomicReference<>(FaultMode.SUCCESS);
    private final AtomicInteger delayMs = new AtomicInteger(3000);
    private final AtomicInteger randomFailurePct = new AtomicInteger(50);
    private final AtomicInteger refundExecutionCount = new AtomicInteger(0);
    private final AtomicInteger depositExecutionCount = new AtomicInteger(0);

    private final Map<String, Map<String, Object>> depositsByRef = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Object>> refundsByIdempotencyKey = new ConcurrentHashMap<>();

    @PostMapping("/deposit")
    public ResponseEntity<Map<String, Object>> deposit(@RequestBody JsonNode payload) {
        depositExecutionCount.incrementAndGet();
        String txId = payload.has("transactionReferenceId") ? payload.get("transactionReferenceId").asText() : "UNKNOWN";
        FaultMode active = mode.get();

        if (active == FaultMode.RANDOM && ThreadLocalRandom.current().nextInt(100) < randomFailurePct.get()) {
            active = FaultMode.ERROR_500;
        }

        if (active == FaultMode.ERROR_500) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("status", "ERROR", "reason", "Simulated provider 500"));
        }
        if (active == FaultMode.DECLINE) {
            String ref = "trustly-tx-" + UUID.randomUUID();
            depositsByRef.put(ref, Map.of("status", "DECLINED", "transactionReferenceId", txId, "updatedAt", Instant.now().toString()));
            return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
                    .body(Map.of("status", "DECLINED", "providerReferenceId", ref, "reason", "Insufficient funds"));
        }
        if (active == FaultMode.SLOW || active == FaultMode.TIMEOUT) {
            sleepQuietly(active == FaultMode.TIMEOUT ? 10_000 : delayMs.get());
        }

        String providerRef = "trustly-tx-" + UUID.randomUUID();
        String redirectUrl = "https://checkout.mock-trustly.com/session/" + UUID.randomUUID();
        depositsByRef.put(providerRef, Map.of(
                "status", active == FaultMode.SLOW ? "PENDING" : "SUCCESS",
                "transactionReferenceId", txId,
                "updatedAt", Instant.now().toString()
        ));

        return ResponseEntity.ok(Map.of(
                "status", "SUCCESS",
                "data", Map.of("redirectUrl", redirectUrl, "providerReferenceId", providerRef)
        ));
    }

    /**
     * Honors Idempotency-Key. In TIMEOUT_AFTER_APPLY mode, applies and persists the refund
     * before delaying past the client read timeout so retries can verify single execution.
     */
    @PostMapping("/refund")
    public ResponseEntity<Map<String, Object>> refund(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody JsonNode payload) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("status", "ERROR", "error", "Idempotency-Key header is required"));
        }
        String key = idempotencyKey.trim();

        Map<String, Object> existing = refundsByIdempotencyKey.get(key);
        if (existing != null) {
            Map<String, Object> replayed = new LinkedHashMap<>(existing);
            replayed.put("replayed", true);
            logger.info("Replayed idempotent refund for key={} refundId={}", key, existing.get("refundId"));
            return ResponseEntity.ok(replayed);
        }

        String refundId = "refund-" + UUID.randomUUID();
        Map<String, Object> applied = Map.of(
                "status", "REFUNDED",
                "refundId", refundId,
                "idempotencyKey", key,
                "transactionReferenceId", payload.path("transactionReferenceId").asText(""),
                "amount", payload.path("amount").asText("0"),
                "appliedAt", Instant.now().toString(),
                "replayed", false
        );

        Map<String, Object> raced = refundsByIdempotencyKey.putIfAbsent(key, applied);
        if (raced != null) {
            Map<String, Object> replayed = new LinkedHashMap<>(raced);
            replayed.put("replayed", true);
            return ResponseEntity.ok(replayed);
        }

        refundExecutionCount.incrementAndGet();
        logger.info("Applied refund refundId={} for key={} mode={}", refundId, key, mode.get());

        if (mode.get() == FaultMode.TIMEOUT_AFTER_APPLY) {
            // Switch back to SUCCESS after injecting one timeout so retry succeeds cleanly.
            mode.set(FaultMode.SUCCESS);
            sleepQuietly(delayMs.get());
        } else if (mode.get() == FaultMode.ERROR_500) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("status", "ERROR", "reason", "Simulated refund 500"));
        }

        return ResponseEntity.ok(applied);
    }

    @GetMapping("/status/{providerRef}")
    public ResponseEntity<Map<String, Object>> getStatus(@PathVariable String providerRef) {
        Map<String, Object> data = depositsByRef.get(providerRef);
        if (data == null) {
            return ResponseEntity.ok(Map.of("providerReferenceId", providerRef, "status", "UNKNOWN"));
        }
        Map<String, Object> body = new LinkedHashMap<>(data);
        body.put("providerReferenceId", providerRef);
        return ResponseEntity.ok(body);
    }

    @PostMapping("/admin/mode")
    public ResponseEntity<Map<String, Object>> setMode(
            @RequestParam FaultMode mode,
            @RequestParam(required = false) Integer delayMs,
            @RequestParam(required = false) Integer failurePct) {
        this.mode.set(mode);
        if (delayMs != null) {
            this.delayMs.set(Math.max(0, delayMs));
        }
        if (failurePct != null) {
            this.randomFailurePct.set(Math.min(100, Math.max(0, failurePct)));
        }
        return getStats();
    }

    @GetMapping("/admin/refunds")
    public ResponseEntity<Map<String, Object>> getRefunds() {
        return ResponseEntity.ok(Map.of(
                "executionCount", refundExecutionCount.get(),
                "refunds", refundsByIdempotencyKey.values()
        ));
    }

    @GetMapping("/admin/stats")
    public ResponseEntity<Map<String, Object>> getStats() {
        return ResponseEntity.ok(Map.of(
                "mode", mode.get().name(),
                "delayMs", delayMs.get(),
                "randomFailurePct", randomFailurePct.get(),
                "depositExecutionCount", depositExecutionCount.get(),
                "refundExecutionCount", refundExecutionCount.get(),
                "storedRefundKeys", refundsByIdempotencyKey.size()
        ));
    }

    @PostMapping("/admin/reset")
    public ResponseEntity<Map<String, Object>> reset() {
        mode.set(FaultMode.SUCCESS);
        delayMs.set(3000);
        refundExecutionCount.set(0);
        depositExecutionCount.set(0);
        depositsByRef.clear();
        refundsByIdempotencyKey.clear();
        return getStats();
    }

    private void sleepQuietly(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
