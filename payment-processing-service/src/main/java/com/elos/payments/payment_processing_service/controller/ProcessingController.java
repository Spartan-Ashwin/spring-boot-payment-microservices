package com.elos.payments.payment_processing_service.controller;

import com.elos.payments.payment_processing_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_processing_service.dto.ProcessingResponseDTO;
import com.elos.payments.payment_processing_service.dto.ProviderRequestDTO;
import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.exception.IdempotencyConflictException;
import com.elos.payments.payment_processing_service.filter.TraceIdFilter;
import com.elos.payments.payment_processing_service.service.PaymentOutboxPublisher;
import com.elos.payments.payment_processing_service.service.PaymentProcessingService;
import com.elos.payments.payment_processing_service.service.ProviderCircuitBreaker;
import com.elos.payments.payment_processing_service.util.RsaSignatureUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.Map;

@RestController
@RequestMapping("/api/process")
public class ProcessingController {

    private static final Logger logger = LoggerFactory.getLogger(ProcessingController.class);
    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final RsaSignatureUtil rsaUtil;
    private final ObjectMapper objectMapper;
    private final PaymentProcessingService processingService;
    private final ProviderCircuitBreaker circuitBreaker;
    private final PaymentOutboxPublisher outboxPublisher;
    private final WebClient providerWebClient;

    @Autowired
    public ProcessingController(
            RsaSignatureUtil rsaUtil,
            ObjectMapper objectMapper,
            PaymentProcessingService processingService,
            ProviderCircuitBreaker circuitBreaker,
            PaymentOutboxPublisher outboxPublisher,
            @Value("${trustly.provider.url}") String providerServiceUrl) {
        this.rsaUtil = rsaUtil;
        this.objectMapper = objectMapper;
        this.processingService = processingService;
        this.circuitBreaker = circuitBreaker;
        this.outboxPublisher = outboxPublisher;
        this.providerWebClient = WebClient.create(providerServiceUrl);
        logger.info("Configured WebClient for Trustly Provider at: {}", providerServiceUrl);
    }

    @PostMapping(value = "/payment", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ProcessingResponseDTO> processPayment(
            @RequestHeader("X-Signature") String signature,
            @RequestHeader(value = IDEMPOTENCY_HEADER, required = false) String idempotencyKey,
            @RequestBody String payloadAsString) {

        Transaction tx = null;
        String traceId = MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY);

        try {
            PublicKey merchantPublicKey = rsaUtil.loadPublicKey("merchant_public_key.pem");
            if (!rsaUtil.verifySignature(payloadAsString, signature, merchantPublicKey)) {
                logger.error("Request REJECTED: Invalid RSA signature from upstream service.");
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(new ProcessingResponseDTO(null, null, "Invalid RSA signature", null));
            }

            PaymentRequestDTO paymentRequest = objectMapper.readValue(payloadAsString, PaymentRequestDTO.class);

            PaymentProcessingService.CreateOrReplayResult result =
                    processingService.createOrReplay(paymentRequest, idempotencyKey, traceId);
            tx = result.transaction();

            if (result.replayed()) {
                Map<String, Object> replayMeta = Map.of(
                        "providerReferenceId", tx.getProviderReferenceId() == null ? "" : tx.getProviderReferenceId(),
                        "redirectUrl", tx.getRedirectUrl() == null ? "" : tx.getRedirectUrl()
                );
                return ResponseEntity.ok(new ProcessingResponseDTO(
                        tx.getTransactionReferenceId(),
                        tx.getStatus().name(),
                        "Replayed existing payment for idempotent request.",
                        replayMeta,
                        true
                ));
            }

            if (!circuitBreaker.allowRequest()) {
                tx = processingService.transitionStatus(
                        tx.getTransactionReferenceId(),
                        PaymentStatus.FAILED,
                        "Provider circuit breaker is OPEN",
                        "processing-service",
                        traceId,
                        null,
                        null
                );
                outboxPublisher.enqueue(tx.getTransactionReferenceId(), PaymentStatus.FAILED.name(), "Provider circuit breaker open");
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(new ProcessingResponseDTO(tx.getTransactionReferenceId(), PaymentStatus.FAILED.name(),
                                "Provider circuit breaker is OPEN.", circuitBreaker.snapshot()));
            }

            ProviderRequestDTO providerRequest = new ProviderRequestDTO();
            providerRequest.setTransactionReferenceId(tx.getTransactionReferenceId());
            providerRequest.setAmount(tx.getAmount());
            providerRequest.setCurrency(tx.getCurrency());
            providerRequest.setCustomerEmail(tx.getEmail());

            WebClient.RequestBodySpec reqSpec = providerWebClient.post()
                    .uri("/api/provider/trustly/initiate")
                    .contentType(MediaType.APPLICATION_JSON);
            if (traceId != null && !traceId.isBlank()) {
                reqSpec = reqSpec.header(TraceIdFilter.TRACE_ID_HEADER, traceId);
            }

            String providerResponseString = reqSpec
                    .bodyValue(providerRequest)
                    .retrieve()
                    .onStatus(statusCode -> statusCode.isError(), clientResponse ->
                            clientResponse.bodyToMono(String.class).flatMap(errorBody ->
                                    Mono.error(new WebClientResponseException(
                                            clientResponse.statusCode().value(),
                                            errorBody,
                                            null,
                                            errorBody.getBytes(StandardCharsets.UTF_8),
                                            StandardCharsets.UTF_8
                                    ))
                            )
                    )
                    .bodyToMono(String.class)
                    .block();

            JsonNode providerNode = objectMapper.readTree(providerResponseString);
            circuitBreaker.recordSuccess();
            String providerRef = providerNode.path("data").path("providerReferenceId").asText(null);
            String redirectUrl = providerNode.path("data").path("redirectUrl").asText(null);

            tx = processingService.transitionStatus(
                    tx.getTransactionReferenceId(),
                    PaymentStatus.PENDING,
                    "Provider session initiated",
                    "processing-service",
                    traceId,
                    providerRef,
                    redirectUrl
            );
            outboxPublisher.enqueue(tx.getTransactionReferenceId(), PaymentStatus.PENDING.name(), "Payment pending provider confirmation");

            return ResponseEntity.ok(new ProcessingResponseDTO(
                    tx.getTransactionReferenceId(),
                    tx.getStatus().name(),
                    "Payment processing initiated.",
                    providerNode,
                    false
            ));

        } catch (IdempotencyConflictException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new ProcessingResponseDTO(null, null, ex.getMessage(), null));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new ProcessingResponseDTO(null, null, ex.getMessage(), null));
        } catch (WebClientResponseException ex) {
            circuitBreaker.recordFailure();
            logger.error("Call to Trustly Provider failed for transaction [{}].",
                    tx != null ? tx.getTransactionReferenceId() : "UNKNOWN", ex);
            if (tx != null) {
                tx = processingService.transitionStatus(
                        tx.getTransactionReferenceId(),
                        PaymentStatus.FAILED,
                        "Provider returned HTTP " + ex.getStatusCode().value(),
                        "processing-service",
                        traceId,
                        null,
                        null
                );
            }
            return ResponseEntity.status(ex.getStatusCode())
                    .body(new ProcessingResponseDTO(
                            tx != null ? tx.getTransactionReferenceId() : null,
                            PaymentStatus.FAILED.name(),
                            "Downstream service error.",
                            ex.getResponseBodyAsString()
                    ));
        } catch (Exception e) {
            if (tx != null && tx.getStatus() == PaymentStatus.CREATED) {
                circuitBreaker.recordFailure();
            }
            logger.error("Unexpected error during payment processing for transaction [{}].",
                    tx != null ? tx.getTransactionReferenceId() : "UNKNOWN", e);
            if (tx != null && tx.getStatus() == PaymentStatus.CREATED) {
                tx = processingService.transitionStatus(
                        tx.getTransactionReferenceId(),
                        PaymentStatus.FAILED,
                        "Internal error: " + e.getMessage(),
                        "processing-service",
                        traceId,
                        null,
                        null
                );
            }
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(new ProcessingResponseDTO(
                            tx != null ? tx.getTransactionReferenceId() : null,
                            PaymentStatus.FAILED.name(),
                            "An internal error occurred.",
                            e.getMessage()
                    ));
        }
    }
}
