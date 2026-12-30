package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.exception.InvalidStateTransitionException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PaymentStateMachineTest {

    private final PaymentStateMachine stateMachine = new PaymentStateMachine();

    @Test
    void allowsValidLifecycleTransitions() {
        assertDoesNotThrow(() -> stateMachine.assertTransition(PaymentStatus.CREATED, PaymentStatus.PENDING));
        assertDoesNotThrow(() -> stateMachine.assertTransition(PaymentStatus.CREATED, PaymentStatus.FAILED));
        assertDoesNotThrow(() -> stateMachine.assertTransition(PaymentStatus.PENDING, PaymentStatus.APPROVED));
        assertDoesNotThrow(() -> stateMachine.assertTransition(PaymentStatus.PENDING, PaymentStatus.FAILED));
        assertDoesNotThrow(() -> stateMachine.assertTransition(PaymentStatus.PENDING, PaymentStatus.EXPIRED));
        assertDoesNotThrow(() -> stateMachine.assertTransition(PaymentStatus.APPROVED, PaymentStatus.REFUNDED));
    }

    @Test
    void rejectsIllegalAndTerminalTransitions() {
        assertThrows(InvalidStateTransitionException.class,
                () -> stateMachine.assertTransition(PaymentStatus.FAILED, PaymentStatus.APPROVED));
        assertThrows(InvalidStateTransitionException.class,
                () -> stateMachine.assertTransition(PaymentStatus.CREATED, PaymentStatus.APPROVED));
        assertThrows(InvalidStateTransitionException.class,
                () -> stateMachine.assertTransition(PaymentStatus.APPROVED, PaymentStatus.PENDING));
        assertThrows(InvalidStateTransitionException.class,
                () -> stateMachine.assertTransition(PaymentStatus.EXPIRED, PaymentStatus.APPROVED));
        assertThrows(InvalidStateTransitionException.class,
                () -> stateMachine.assertTransition(PaymentStatus.REFUNDED, PaymentStatus.APPROVED));
    }
}
