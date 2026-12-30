package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.entity.PaymentOutboxEvent;
import com.elos.payments.payment_processing_service.repository.PaymentOutboxEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Pageable;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class PaymentOutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(PaymentOutboxPublisher.class);
    public static final String STATUS_QUEUE = "payment-status-updates";

    private final PaymentOutboxEventRepository outboxRepository;
    private final JmsTemplate jmsTemplate;
    private final ObjectMapper objectMapper;
    private final int maxAttempts;
    private final AtomicBoolean paused = new AtomicBoolean(false);

    public PaymentOutboxPublisher(
            PaymentOutboxEventRepository outboxRepository,
            JmsTemplate jmsTemplate,
            ObjectMapper objectMapper,
            @Value("${payment.outbox.max-attempts:5}") int maxAttempts) {
        this.outboxRepository = outboxRepository;
        this.jmsTemplate = jmsTemplate;
        this.objectMapper = objectMapper;
        this.maxAttempts = maxAttempts;
    }

    public PaymentOutboxEvent enqueue(String txRef, String status, String message) {
        try {
            String eventId = UUID.randomUUID().toString();
            String payload = objectMapper.writeValueAsString(Map.of(
                    "eventId", eventId,
                    "transactionReferenceId", txRef,
                    "status", status,
                    "message", message,
                    "timestamp", Instant.now().toString()
            ));
            PaymentOutboxEvent event = new PaymentOutboxEvent();
            event.setEventId(eventId);
            event.setAggregateId(txRef);
            event.setDestination(STATUS_QUEUE);
            event.setPayload(payload);
            event.setStatus(PaymentOutboxEvent.OutboxStatus.PENDING);
            event.setNextAttemptAt(Instant.now());
            return outboxRepository.save(event);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize payment outbox event", e);
        }
    }

    @Scheduled(fixedDelay = 1000)
    public void publishPending() {
        if (paused.get()) {
            return;
        }
        List<PaymentOutboxEvent> batch = outboxRepository
                .findByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(
                        PaymentOutboxEvent.OutboxStatus.PENDING,
                        Instant.now(),
                        Pageable.ofSize(25)
                );

        for (PaymentOutboxEvent event : batch) {
            try {
                jmsTemplate.convertAndSend(event.getDestination(), event.getPayload());
                event.setStatus(PaymentOutboxEvent.OutboxStatus.PUBLISHED);
                event.setPublishedAt(Instant.now());
                event.setLastError(null);
                outboxRepository.save(event);
            } catch (Exception e) {
                int attempts = event.getAttempts() + 1;
                event.setAttempts(attempts);
                event.setLastError(e.getMessage());
                if (attempts >= maxAttempts) {
                    event.setStatus(PaymentOutboxEvent.OutboxStatus.FAILED);
                    log.error("Payment outbox event {} exhausted retries", event.getEventId(), e);
                } else {
                    long delaySeconds = Math.min(60L, 1L << Math.min(attempts, 5));
                    event.setNextAttemptAt(Instant.now().plusSeconds(delaySeconds));
                }
                outboxRepository.save(event);
            }
        }
    }

    public boolean isPaused() {
        return paused.get();
    }

    public void setPaused(boolean paused) {
        this.paused.set(paused);
    }
}
