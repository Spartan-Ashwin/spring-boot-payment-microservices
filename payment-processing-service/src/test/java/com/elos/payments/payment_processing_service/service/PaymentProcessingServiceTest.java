package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_processing_service.dto.UserDTO;
import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.entity.Transaction;
import com.elos.payments.payment_processing_service.entity.TransactionStatusHistory;
import com.elos.payments.payment_processing_service.exception.IdempotencyConflictException;
import com.elos.payments.payment_processing_service.exception.InvalidStateTransitionException;
import com.elos.payments.payment_processing_service.repository.TransactionRepository;
import com.elos.payments.payment_processing_service.repository.TransactionStatusHistoryRepository;
import com.elos.payments.payment_processing_service.util.RequestHashUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentProcessingServiceTest {

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private TransactionStatusHistoryRepository historyRepository;

    @Spy
    private PaymentStateMachine stateMachine = new PaymentStateMachine();

    @InjectMocks
    private PaymentProcessingService service;

    @Test
    void createsTransactionAndWritesInitialHistory() {
        PaymentRequestDTO req = buildRequest("m-100", "buyer@example.com", new BigDecimal("250.00"), "USD");
        when(transactionRepository.findByIdempotencyKey("idem-1")).thenReturn(Optional.empty());
        when(transactionRepository.findByMerchantTransactionId("m-100")).thenReturn(Optional.empty());
        when(transactionRepository.saveAndFlush(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));

        PaymentProcessingService.CreateOrReplayResult result = service.createOrReplay(req, "idem-1", "trace-1");

        assertFalse(result.replayed());
        assertEquals(PaymentStatus.CREATED, result.transaction().getStatus());
        assertEquals(new BigDecimal("250.00"), result.transaction().getAmount());
        assertEquals("trace-1", result.transaction().getTraceId());

        ArgumentCaptor<TransactionStatusHistory> historyCaptor = ArgumentCaptor.forClass(TransactionStatusHistory.class);
        verify(historyRepository).save(historyCaptor.capture());
        assertNull(historyCaptor.getValue().getFromStatus());
        assertEquals(PaymentStatus.CREATED, historyCaptor.getValue().getToStatus());
    }

    @Test
    void replaysExistingTransactionWhenSameKeyAndSameHash() {
        PaymentRequestDTO req = buildRequest("m-101", "buyer@example.com", new BigDecimal("100.00"), "EUR");
        Transaction existing = new Transaction();
        existing.setTransactionReferenceId("ref-101");
        existing.setMerchantTransactionId("m-101");
        existing.setIdempotencyKey("idem-101");
        existing.setRequestHash(RequestHashUtil.sha256(req));
        existing.setStatus(PaymentStatus.PENDING);

        when(transactionRepository.findByIdempotencyKey("idem-101")).thenReturn(Optional.of(existing));

        PaymentProcessingService.CreateOrReplayResult result = service.createOrReplay(req, "idem-101", "trace-2");

        assertTrue(result.replayed());
        assertEquals("ref-101", result.transaction().getTransactionReferenceId());
        verify(transactionRepository, never()).saveAndFlush(any());
        verify(historyRepository, never()).save(any());
    }

    @Test
    void throwsConflictWhenSameKeyWithDifferentPayload() {
        PaymentRequestDTO original = buildRequest("m-102", "buyer@example.com", new BigDecimal("100.00"), "USD");
        PaymentRequestDTO tampered = buildRequest("m-102", "buyer@example.com", new BigDecimal("999.00"), "USD");

        Transaction existing = new Transaction();
        existing.setTransactionReferenceId("ref-102");
        existing.setMerchantTransactionId("m-102");
        existing.setIdempotencyKey("idem-102");
        existing.setRequestHash(RequestHashUtil.sha256(original));

        when(transactionRepository.findByIdempotencyKey("idem-102")).thenReturn(Optional.of(existing));

        assertThrows(IdempotencyConflictException.class,
                () -> service.createOrReplay(tampered, "idem-102", "trace-3"));
    }

    @Test
    void transitionStatusWritesHistoryAndRejectsIllegalMove() {
        Transaction tx = new Transaction();
        tx.setTransactionReferenceId("ref-200");
        tx.setStatus(PaymentStatus.FAILED);
        when(transactionRepository.findByTransactionReferenceId("ref-200")).thenReturn(Optional.of(tx));

        assertThrows(InvalidStateTransitionException.class,
                () -> service.transitionStatus("ref-200", PaymentStatus.APPROVED, "bad move", "admin", "t1", null, null));
        verify(historyRepository, never()).save(any());

        tx.setStatus(PaymentStatus.CREATED);
        when(transactionRepository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));
        Transaction updated = service.transitionStatus("ref-200", PaymentStatus.PENDING, "provider ok", "svc", "t2", "prov-1", "https://pay");

        assertEquals(PaymentStatus.PENDING, updated.getStatus());
        assertEquals("prov-1", updated.getProviderReferenceId());
        verify(historyRepository).save(any(TransactionStatusHistory.class));
    }

    private PaymentRequestDTO buildRequest(String merchantId, String email, BigDecimal amount, String currency) {
        UserDTO user = new UserDTO();
        user.setEmail(email);
        PaymentRequestDTO dto = new PaymentRequestDTO();
        dto.setMerchantTransactionId(merchantId);
        dto.setUser(user);
        dto.setAmount(amount);
        dto.setCurrency(currency);
        return dto;
    }
}
