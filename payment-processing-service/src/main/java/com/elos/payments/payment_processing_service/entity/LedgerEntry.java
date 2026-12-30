package com.elos.payments.payment_processing_service.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(
        name = "ledger_entries",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_ledger_group_account_dir",
                columnNames = {"entryGroupKey", "accountCode", "direction"}
        ),
        indexes = @Index(name = "idx_ledger_tx_ref", columnList = "transactionReferenceId")
)
@Data
@NoArgsConstructor
public class LedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String transactionReferenceId;

    @Column(nullable = false, length = 128)
    private String entryGroupKey;

    @Column(nullable = false, length = 48)
    private String accountCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    private EntryDirection direction;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 8)
    private String currency;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    public LedgerEntry(
            String transactionReferenceId,
            String entryGroupKey,
            String accountCode,
            EntryDirection direction,
            BigDecimal amount,
            String currency) {
        this.transactionReferenceId = transactionReferenceId;
        this.entryGroupKey = entryGroupKey;
        this.accountCode = accountCode;
        this.direction = direction;
        this.amount = amount;
        this.currency = currency;
        this.createdAt = Instant.now();
    }

    public enum EntryDirection {
        DEBIT,
        CREDIT
    }
}
