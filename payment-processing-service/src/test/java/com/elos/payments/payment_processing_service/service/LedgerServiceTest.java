package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.entity.LedgerEntry;
import com.elos.payments.payment_processing_service.repository.LedgerEntryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LedgerServiceTest {

    @Mock
    private LedgerEntryRepository ledgerRepository;

    @InjectMocks
    private LedgerService ledgerService;

    @Test
    void approvalAndRefundEntriesStayBalancedAndNetToZero() {
        List<LedgerEntry> stored = new ArrayList<>();
        when(ledgerRepository.existsByEntryGroupKey(any())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            return stored.stream().anyMatch(e -> e.getEntryGroupKey().equals(key));
        });
        when(ledgerRepository.save(any(LedgerEntry.class))).thenAnswer(inv -> {
            LedgerEntry entry = inv.getArgument(0);
            stored.add(entry);
            return entry;
        });
        when(ledgerRepository.findByTransactionReferenceIdOrderByCreatedAtAscIdAsc("tx-1"))
                .thenReturn(stored);

        ledgerService.postApproval("tx-1", new BigDecimal("150.00"), "USD");
        // Duplicate posting for the same group key must be ignored.
        ledgerService.postApproval("tx-1", new BigDecimal("150.00"), "USD");
        assertEquals(2, stored.size());

        LedgerService.LedgerSummary afterApprove = ledgerService.summarize("tx-1");
        assertTrue(afterApprove.balanced());
        assertEquals(0, afterApprove.merchantNet().compareTo(new BigDecimal("150.00")));

        ledgerService.postRefund("tx-1", "refund:tx-1", new BigDecimal("150.00"), "USD");
        ledgerService.postRefund("tx-1", "refund:tx-1", new BigDecimal("150.00"), "USD");
        assertEquals(4, stored.size());

        LedgerService.LedgerSummary afterRefund = ledgerService.summarize("tx-1");
        assertTrue(afterRefund.balanced());
        assertEquals(0, afterRefund.merchantNet().compareTo(BigDecimal.ZERO));
    }
}
