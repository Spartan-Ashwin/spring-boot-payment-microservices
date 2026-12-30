package com.elos.payments.payment_processing_service.repository;

import com.elos.payments.payment_processing_service.entity.TransactionStatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TransactionStatusHistoryRepository extends JpaRepository<TransactionStatusHistory, Long> {
    List<TransactionStatusHistory> findByTransactionReferenceIdOrderByCreatedAtAscIdAsc(String transactionReferenceId);
}
