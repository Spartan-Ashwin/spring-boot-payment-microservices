package com.elos.payments.payment_processing_service.service;

import com.elos.payments.payment_processing_service.entity.PaymentStatus;
import com.elos.payments.payment_processing_service.exception.InvalidStateTransitionException;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * Enforces legal payment lifecycle transitions.
 * Refund endpoint execution is planned for Phase 1B; the APPROVED -> REFUNDED transition rule is reserved here.
 */
@Component
public class PaymentStateMachine {

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = new EnumMap<>(PaymentStatus.class);

    static {
        ALLOWED.put(PaymentStatus.CREATED, Set.of(PaymentStatus.PENDING, PaymentStatus.FAILED));
        ALLOWED.put(PaymentStatus.PENDING, Set.of(PaymentStatus.APPROVED, PaymentStatus.FAILED, PaymentStatus.EXPIRED));
        ALLOWED.put(PaymentStatus.APPROVED, Set.of(PaymentStatus.REFUNDED));
        ALLOWED.put(PaymentStatus.FAILED, Set.of());
        ALLOWED.put(PaymentStatus.EXPIRED, Set.of());
        ALLOWED.put(PaymentStatus.REFUNDED, Set.of());
    }

    public boolean canTransition(PaymentStatus from, PaymentStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public void assertTransition(PaymentStatus from, PaymentStatus to) {
        if (!canTransition(from, to)) {
            throw new InvalidStateTransitionException(
                    "Invalid payment status transition: " + from + " -> " + to + ". Allowed: " + allowedNextStates(from)
            );
        }
    }

    public Set<PaymentStatus> allowedNextStates(PaymentStatus from) {
        if (from == null) {
            return Set.of();
        }
        return ALLOWED.getOrDefault(from, Set.of());
    }
}
