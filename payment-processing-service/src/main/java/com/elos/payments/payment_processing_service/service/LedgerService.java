package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.entity.LedgerEntry;
import com.elos.payments.payment_processing_service.entity.LedgerEntry.EntryDirection;
import com.elos.payments.payment_processing_service.repository.LedgerEntryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
public class LedgerService {

    public static final String CUSTOMER_CLEARING = "CUSTOMER_CLEARING";
    public static final String MERCHANT_SETTLEMENT = "MERCHANT_SETTLEMENT";

    private final LedgerEntryRepository ledgerRepository;

    public LedgerService(LedgerEntryRepository ledgerRepository) {
        this.ledgerRepository = ledgerRepository;
    }

    @Transactional
    public void postApproval(String txRef, BigDecimal amount, String currency) {
        String groupKey = "approve:" + txRef;
        if (ledgerRepository.existsByEntryGroupKey(groupKey)) {
            return;
        }
        ledgerRepository.save(new LedgerEntry(txRef, groupKey, CUSTOMER_CLEARING, EntryDirection.DEBIT, amount, currency));
        ledgerRepository.save(new LedgerEntry(txRef, groupKey, MERCHANT_SETTLEMENT, EntryDirection.CREDIT, amount, currency));
    }

    @Transactional
    public void postRefund(String txRef, String refundKey, BigDecimal amount, String currency) {
        String groupKey = "refund:" + refundKey;
        if (ledgerRepository.existsByEntryGroupKey(groupKey)) {
            return;
        }
        ledgerRepository.save(new LedgerEntry(txRef, groupKey, MERCHANT_SETTLEMENT, EntryDirection.DEBIT, amount, currency));
        ledgerRepository.save(new LedgerEntry(txRef, groupKey, CUSTOMER_CLEARING, EntryDirection.CREDIT, amount, currency));
    }

    @Transactional(readOnly = true)
    public LedgerSummary summarize(String txRef) {
        List<LedgerEntry> entries = ledgerRepository.findByTransactionReferenceIdOrderByCreatedAtAscIdAsc(txRef);
        BigDecimal totalDebits = BigDecimal.ZERO;
        BigDecimal totalCredits = BigDecimal.ZERO;
        BigDecimal merchantNet = BigDecimal.ZERO;

        for (LedgerEntry e : entries) {
            if (e.getDirection() == EntryDirection.DEBIT) {
                totalDebits = totalDebits.add(e.getAmount());
                if (MERCHANT_SETTLEMENT.equals(e.getAccountCode())) {
                    merchantNet = merchantNet.subtract(e.getAmount());
                }
            } else {
                totalCredits = totalCredits.add(e.getAmount());
                if (MERCHANT_SETTLEMENT.equals(e.getAccountCode())) {
                    merchantNet = merchantNet.add(e.getAmount());
                }
            }
        }
        boolean balanced = totalDebits.compareTo(totalCredits) == 0;
        return new LedgerSummary(entries, totalDebits, totalCredits, merchantNet, balanced);
    }

    public record LedgerSummary(
            List<LedgerEntry> entries,
            BigDecimal totalDebits,
            BigDecimal totalCredits,
            BigDecimal merchantNet,
            boolean balanced) {
    }
}
