package com.elos.payments.trustly_provider_service.controller;

import com.elos.payments.trustly_provider_service.document.TrustlyApiLog;
import com.elos.payments.trustly_provider_service.dto.ProviderRequestDTO;
import com.elos.payments.trustly_provider_service.service.TrustlyService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/provider")
public class TrustlyController {

    private final TrustlyService trustlyService;
    private final ObjectMapper objectMapper;

    public TrustlyController(TrustlyService trustlyService, ObjectMapper objectMapper) {
        this.trustlyService = trustlyService;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/trustly/initiate")
    public ResponseEntity<String> initiatePayment(
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId,
            @RequestBody ProviderRequestDTO request) throws Exception {
        return ResponseEntity.ok(trustlyService.processTrustlyPayment(request, traceId));
    }

    @PostMapping(value = "/trustly/refund", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> refundPayment(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId,
            @RequestBody String rawBody) throws Exception {
        JsonNode node = objectMapper.readTree(rawBody);
        String txRef = node.path("transactionReferenceId").asText("UNKNOWN");
        return ResponseEntity.ok(trustlyService.processRefund(idempotencyKey, rawBody, txRef, traceId));
    }

    @GetMapping(value = "/trustly/status/{providerRef}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> getProviderStatus(@PathVariable String providerRef) {
        return ResponseEntity.ok(trustlyService.fetchProviderStatus(providerRef));
    }

    @GetMapping("/logs/{transactionReferenceId}")
    public ResponseEntity<List<TrustlyApiLog>> getLogs(@PathVariable String transactionReferenceId) {
        return ResponseEntity.ok(trustlyService.getLogs(transactionReferenceId));
    }
}
