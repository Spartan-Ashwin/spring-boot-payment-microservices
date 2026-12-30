package com.elos.payments.payment_processing_service.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(
        name = "transactions",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_tx_merchant_id", columnNames = "merchantTransactionId"),
                @UniqueConstraint(name = "uq_tx_reference_id", columnNames = "transactionReferenceId"),
                @UniqueConstraint(name = "uq_tx_idempotency_key", columnNames = "idempotencyKey")
        }
)
@Data
public class Transaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 128)
    private String merchantTransactionId;

    @Column(nullable = false, length = 64)
    private String transactionReferenceId;

    @Column(nullable = false, length = 128)
    private String idempotencyKey;

    @Column(nullable = false, length = 64)
    private String requestHash;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 8)
    private String currency;

    @Column(nullable = false, length = 255)
    private String email;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private PaymentStatus status;

    @Column(length = 128)
    private String traceId;

    @Column(length = 128)
    private String providerReferenceId;

    @Column(length = 512)
    private String redirectUrl;

    @Column(nullable = false)
    private Instant createdDate = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    private Instant expiresAt;

    @Version
    private Long version;
}
