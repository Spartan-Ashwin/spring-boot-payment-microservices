package com.elos.payments.payment_processing_service.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(
        name = "transaction_status_history",
        indexes = @Index(name = "idx_history_tx_ref", columnList = "transactionReferenceId")
)
@Data
@NoArgsConstructor
public class TransactionStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String transactionReferenceId;

    @Enumerated(EnumType.STRING)
    @Column(length = 24)
    private PaymentStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private PaymentStatus toStatus;

    @Column(nullable = false, length = 255)
    private String reason;

    @Column(nullable = false, length = 64)
    private String changedBy;

    @Column(length = 128)
    private String traceId;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public TransactionStatusHistory(
            String transactionReferenceId,
            PaymentStatus fromStatus,
            PaymentStatus toStatus,
            String reason,
            String changedBy,
            String traceId) {
        this.transactionReferenceId = transactionReferenceId;
        this.fromStatus = fromStatus;
        this.toStatus = toStatus;
        this.reason = reason;
        this.changedBy = changedBy;
        this.traceId = traceId;
        this.createdAt = Instant.now();
    }
}
