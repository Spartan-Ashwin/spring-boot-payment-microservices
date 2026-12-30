package com.elos.payments.payment_processing_service.repository;

import com.elos.payments.payment_processing_service.entity.NotificationRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface NotificationRecordRepository extends JpaRepository<NotificationRecord, Long> {
    boolean existsByEventId(String eventId);

    List<NotificationRecord> findTop50ByOrderByIdDesc();

    List<NotificationRecord> findByTransactionReferenceIdOrderByReceivedAtAsc(String transactionReferenceId);
}
