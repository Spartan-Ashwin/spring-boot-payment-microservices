package com.elos.payments.payment_validation_service.service;

import com.elos.payments.payment_validation_service.dto.PaymentRequestDTO;
import com.elos.payments.payment_validation_service.entity.PaymentAttempt;
import com.elos.payments.payment_validation_service.repository.PaymentAttemptRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists payment attempt audit records in an independent transaction so
 * database locks are released before downstream network calls begin.
 */
@Service
public class PaymentAttemptService {

    private static final Logger log = LoggerFactory.getLogger(PaymentAttemptService.class);

    private final PaymentAttemptRepository attemptRepository;

    public PaymentAttemptService(PaymentAttemptRepository attemptRepository) {
        this.attemptRepository = attemptRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAttempt(PaymentRequestDTO paymentRequest) {
        PaymentAttempt attempt = new PaymentAttempt();
        attempt.setEmail(paymentRequest.getUser().getEmail());
        attemptRepository.save(attempt);
        log.info("Successfully recorded payment attempt for user: {}", paymentRequest.getUser().getEmail());
    }
}
