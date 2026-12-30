package com.elos.payments.payment_processing_service.service;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lightweight circuit breaker protecting downstream provider calls (CLOSED -> OPEN -> HALF_OPEN).
 */
@Component
public class ProviderCircuitBreaker {

    public enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    private static final int FAILURE_THRESHOLD = 3;
    private static final Duration OPEN_DURATION = Duration.ofSeconds(15);

    private final AtomicReference<State> state = new AtomicReference<>(State.CLOSED);
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicReference<Instant> openedAt = new AtomicReference<>(null);

    public boolean allowRequest() {
        State current = state.get();
        if (current == State.CLOSED) {
            return true;
        }
        if (current == State.OPEN) {
            Instant opened = openedAt.get();
            if (opened != null && Duration.between(opened, Instant.now()).compareTo(OPEN_DURATION) >= 0) {
                return state.compareAndSet(State.OPEN, State.HALF_OPEN);
            }
            return false;
        }
        return true;
    }

    public void recordSuccess() {
        consecutiveFailures.set(0);
        state.set(State.CLOSED);
        openedAt.set(null);
    }

    public void recordFailure() {
        int fails = consecutiveFailures.incrementAndGet();
        if (state.get() == State.HALF_OPEN || fails >= FAILURE_THRESHOLD) {
            state.set(State.OPEN);
            openedAt.set(Instant.now());
        }
    }

    public State getState() {
        return state.get();
    }

    public Map<String, Object> snapshot() {
        return Map.of(
                "state", state.get().name(),
                "consecutiveFailures", consecutiveFailures.get(),
                "failureThreshold", FAILURE_THRESHOLD,
                "openDurationSeconds", OPEN_DURATION.getSeconds(),
                "openedAt", openedAt.get() == null ? "" : openedAt.get().toString()
        );
    }
}
