package com.elos.payments.payment_processing_service.repository;

import com.elos.payments.payment_processing_service.entity.LedgerEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {
    List<LedgerEntry> findByTransactionReferenceIdOrderByCreatedAtAscIdAsc(String transactionReferenceId);

    boolean existsByEntryGroupKey(String entryGroupKey);
}
