package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.entity.NotificationRecord;
import com.elos.payments.payment_processing_service.repository.NotificationRecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jms.annotation.JmsListener;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class PaymentNotificationConsumer {

    private static final Logger log = LoggerFactory.getLogger(PaymentNotificationConsumer.class);
    public static final String DLQ_NAME = "payment-status-updates.DLQ";

    private final NotificationRecordRepository notificationRepository;
    private final JmsTemplate jmsTemplate;
    private final ObjectMapper objectMapper;

    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicInteger failNextCount = new AtomicInteger(0);
    private final List<String> dlqMessages = new CopyOnWriteArrayList<>();

    public PaymentNotificationConsumer(
            NotificationRecordRepository notificationRepository,
            JmsTemplate jmsTemplate,
            ObjectMapper objectMapper) {
        this.notificationRepository = notificationRepository;
        this.jmsTemplate = jmsTemplate;
        this.objectMapper = objectMapper;
    }

    @JmsListener(destination = PaymentOutboxPublisher.STATUS_QUEUE)
    public void onStatusUpdate(String rawPayload) {
        if (paused.get()) {
            sendToDlq(rawPayload, "consumer-paused");
            return;
        }
        int remainingFailures = failNextCount.getAndUpdate(v -> v > 0 ? v - 1 : 0);
        if (remainingFailures > 0) {
            log.warn("Simulated consumer failure ({} left); routing to DLQ", remainingFailures - 1);
            sendToDlq(rawPayload, "simulated-failure");
            return;
        }
        processPayload(rawPayload);
    }

    public boolean processPayload(String rawPayload) {
        try {
            JsonNode node = objectMapper.readTree(rawPayload);
            String eventId = node.path("eventId").asText("");
            if (eventId.isBlank()) {
                eventId = "legacy-" + rawPayload.hashCode();
            }
            if (notificationRepository.existsByEventId(eventId)) {
                log.info("Skipping duplicate payment notification eventId={}", eventId);
                return false;
            }
            NotificationRecord record = new NotificationRecord();
            record.setEventId(eventId);
            record.setTransactionReferenceId(node.path("transactionReferenceId").asText("UNKNOWN"));
            record.setStatus(node.path("status").asText("UNKNOWN"));
            record.setMessage(node.path("message").asText(""));
            record.setDeliveryStatus("DELIVERED_MOCK_WEBHOOK");
            record.setReceivedAt(Instant.now());
            notificationRepository.save(record);
            return true;
        } catch (Exception e) {
            log.error("Failed to process payment notification; routing to DLQ", e);
            sendToDlq(rawPayload, e.getMessage());
            return false;
        }
    }

    public void replayDlqMessage(int index) {
        if (index < 0 || index >= dlqMessages.size()) {
            throw new IllegalArgumentException("Invalid DLQ index: " + index);
        }
        String payload = dlqMessages.remove(index);
        jmsTemplate.convertAndSend(PaymentOutboxPublisher.STATUS_QUEUE, payload);
    }

    private void sendToDlq(String rawPayload, String reason) {
        dlqMessages.add(rawPayload);
        try {
            jmsTemplate.convertAndSend(DLQ_NAME, rawPayload, msg -> {
                msg.setStringProperty("dlqReason", reason);
                return msg;
            });
        } catch (Exception ex) {
            log.warn("Could not publish message to {}: {}", DLQ_NAME, ex.getMessage());
        }
    }

    public boolean isPaused() {
        return paused.get();
    }

    public void setPaused(boolean paused) {
        this.paused.set(paused);
    }

    public int getFailNextCount() {
        return failNextCount.get();
    }

    public void setFailNextCount(int count) {
        this.failNextCount.set(Math.max(0, count));
    }

    public List<String> getDlqMessages() {
        return List.copyOf(dlqMessages);
    }
}
