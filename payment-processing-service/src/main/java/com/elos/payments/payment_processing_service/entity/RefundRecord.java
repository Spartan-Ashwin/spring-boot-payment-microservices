package com.elos.payments.payment_processing_service.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(
        name = "refund_records",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_refund_idempotency_key", columnNames = "idempotencyKey"),
                @UniqueConstraint(name = "uq_refund_tx_ref", columnNames = "transactionReferenceId")
        }
)
@Data
@NoArgsConstructor
public class RefundRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String transactionReferenceId;

    @Column(nullable = false, length = 128)
    private String idempotencyKey;

    @Column(length = 128)
    private String providerRefundId;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 8)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private RefundStatus status;

    @Column(length = 512)
    private String lastError;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    public enum RefundStatus {
        PENDING,
        COMPLETED,
        MANUAL_REVIEW
    }
}
