package com.elos.payments.payment_processing_service.repository;

import com.elos.payments.payment_processing_service.entity.RefundRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface RefundRecordRepository extends JpaRepository<RefundRecord, Long> {
    Optional<RefundRecord> findByIdempotencyKey(String idempotencyKey);

    Optional<RefundRecord> findByTransactionReferenceId(String transactionReferenceId);
}
