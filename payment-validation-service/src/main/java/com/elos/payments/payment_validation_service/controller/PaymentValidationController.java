package com.elos.payments.payment_validation_service.controller;

import com.elos.payments.payment_validation_service.config.CacheInitializer;
import com.elos.payments.payment_validation_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_validation_service.exception.ThresholdExceededException;
import com.elos.payments.payment_validation_service.exception.ValidationException;
import com.elos.payments.payment_validation_service.filter.TraceIdFilter;
import com.elos.payments.payment_validation_service.service.PaymentAttemptService;
import com.elos.payments.payment_validation_service.service.ValidationManager;
import com.elos.payments.payment_validation_service.util.RsaSignatureUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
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
import org.springframework.web.util.ContentCachingRequestWrapper;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.util.Map;

@RestController
@RequestMapping("/api/validate")
public class PaymentValidationController {

    private static final Logger log = LoggerFactory.getLogger(PaymentValidationController.class);
    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final PaymentAttemptService attemptService;
    private final ValidationManager validationManager;
    private final CacheInitializer cacheInitializer;
    private final RsaSignatureUtil rsaUtil;
    private final ObjectMapper objectMapper;
    private final WebClient processingServiceClient;

    @Autowired
    public PaymentValidationController(
            PaymentAttemptService attemptService,
            ValidationManager validationManager,
            CacheInitializer cacheInitializer,
            RsaSignatureUtil rsaUtil,
            ObjectMapper objectMapper,
            @Value("${payment.processing.url}") String processingServiceUrl) {
        this.attemptService = attemptService;
        this.validationManager = validationManager;
        this.cacheInitializer = cacheInitializer;
        this.rsaUtil = rsaUtil;
        this.objectMapper = objectMapper;
        this.processingServiceClient = WebClient.create(processingServiceUrl);
        log.info("Configured WebClient for Payment Processing Service at: {}", processingServiceUrl);
    }

    @PostMapping(value = "/payment", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> validatePayment(HttpServletRequest request) {
        try {
            ContentCachingRequestWrapper requestWrapper = (ContentCachingRequestWrapper) request;
            String requestBody = new String(requestWrapper.getContentAsByteArray(), StandardCharsets.UTF_8);
            PaymentRequestDTO paymentRequest = objectMapper.readValue(requestBody, PaymentRequestDTO.class);

            if (paymentRequest.getUser() == null || paymentRequest.getUser().getEmail() == null
                    || paymentRequest.getUser().getEmail().isBlank()) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(Map.of("code", "MISSING_EMAIL", "error", "User email is required."));
            }

            log.info("Received payment validation request for user: {}", paymentRequest.getUser().getEmail());

            validationManager.executeValidations(paymentRequest);
            attemptService.recordAttempt(paymentRequest);

            PrivateKey merchantPrivateKey = rsaUtil.loadPrivateKey("merchant_private_key.pem");
            String signature = rsaUtil.generateSignature(requestBody, merchantPrivateKey);

            String traceId = MDC.get(TraceIdFilter.MDC_TRACE_ID_KEY);
            String idempotencyKey = requestWrapper.getHeader(IDEMPOTENCY_HEADER);

            WebClient.RequestBodySpec reqSpec = processingServiceClient.post()
                    .uri("/api/process/payment")
                    .header("X-Signature", signature)
                    .contentType(MediaType.APPLICATION_JSON);

            if (traceId != null && !traceId.isBlank()) {
                reqSpec = reqSpec.header(TraceIdFilter.TRACE_ID_HEADER, traceId);
            }
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                reqSpec = reqSpec.header(IDEMPOTENCY_HEADER, idempotencyKey.trim());
            }

            Object processingResponse = reqSpec
                    .bodyValue(requestBody)
                    .retrieve()
                    .onStatus(statusCode -> statusCode.isError(), clientResponse ->
                            clientResponse.bodyToMono(String.class).flatMap(errorBody ->
                                    Mono.error(new WebClientResponseException(
                                            clientResponse.statusCode().value(), errorBody, null, errorBody.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8
                                    ))
                            )
                    )
                    .bodyToMono(Object.class)
                    .block();

            return ResponseEntity.ok(processingResponse);

        } catch (ThresholdExceededException ex) {
            log.warn("Payment rejected due to threshold failure: {}", ex.getMessage());
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("code", "THRESHOLD_EXCEEDED", "error", ex.getMessage()));
        } catch (ValidationException ex) {
            log.warn("Payment rejected due to validation failure [{}]: {}", ex.getCode(), ex.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("code", ex.getCode(), "error", ex.getMessage()));
        } catch (WebClientResponseException ex) {
            log.error("Downstream service returned error. Status: {}, Body: {}", ex.getStatusCode(), ex.getResponseBodyAsString());
            return ResponseEntity.status(ex.getStatusCode()).body(ex.getResponseBodyAsString());
        } catch (Exception ex) {
            log.error("Unexpected internal error during payment validation.", ex);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("code", "INTERNAL_ERROR", "error", "An internal error occurred."));
        }
    }

    @PostMapping("/rules/refresh")
    public ResponseEntity<String> refreshRulesCache() {
        log.info("Manual cache refresh triggered via API.");
        cacheInitializer.refreshCache();
        return ResponseEntity.ok("Validation rules cache has been refreshed successfully.");
    }
}
