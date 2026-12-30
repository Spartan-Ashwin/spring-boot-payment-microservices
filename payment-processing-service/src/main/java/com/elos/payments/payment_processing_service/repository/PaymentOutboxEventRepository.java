package com.elos.payments.payment_processing_service.repository;

import com.elos.payments.payment_processing_service.entity.PaymentOutboxEvent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface PaymentOutboxEventRepository extends JpaRepository<PaymentOutboxEvent, Long> {
    List<PaymentOutboxEvent> findByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(
            PaymentOutboxEvent.OutboxStatus status, Instant now, Pageable pageable);

    long countByStatus(PaymentOutboxEvent.OutboxStatus status);

    List<PaymentOutboxEvent> findTop50ByOrderByIdDesc();
}
