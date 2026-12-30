package com.elos.payments.trustly_provider_service.repository;

import com.elos.payments.trustly_provider_service.document.TrustlyApiLog;
import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.List;

public interface TrustlyApiLogRepository extends MongoRepository<TrustlyApiLog, String> {
    List<TrustlyApiLog> findByTransactionReferenceIdOrderByTimestampAsc(String transactionReferenceId);
}
