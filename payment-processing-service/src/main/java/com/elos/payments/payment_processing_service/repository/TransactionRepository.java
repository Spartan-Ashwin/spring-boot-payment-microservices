package com.elos.payments.payment_processing_service.repository;

import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.Transaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TransactionRepository extends JpaRepository<Transaction, Long> {
    Optional<Transaction> findByTransactionReferenceId(String transactionReferenceId);

    Optional<Transaction> findByMerchantTransactionId(String merchantTransactionId);

    Optional<Transaction> findByIdempotencyKey(String idempotencyKey);

    Page<Transaction> findByStatus(PaymentStatus status, Pageable pageable);

    long countByStatus(PaymentStatus status);

    Optional<Transaction> findFirstByStatusOrderByCreatedDateAsc(PaymentStatus status);
}
