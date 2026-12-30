# Design Contract: Prism Sentinel Nexus & Payment Pipeline

This document records the locked engineering contract across both repositories, including exact SQL invariants, concurrency rules, failure semantics, and implementation status.

## Port Map (Zero Collisions)

| Service | Port | Status |
|---|---|---|
| `sentinel-booking-service` | `8080` | Planned (Prism Phase 2) |
| `prism-command-service` | `8081` | Planned (Prism Phase 2) |
| `prism-search-service` | `8082` | Planned (Prism Phase 2) |
| `prism-debezium` | `8085` | Planned (Prism Phase 2) |
| `demo-gateway` (BFF) | `8090` | Planned (Phase 3) |
| `payment-validation-service` | `8091` | **IMPLEMENTED (Phase 1A)** |
| `payment-processing-service` | `8092` | **IMPLEMENTED (Phase 1A)** |
| `trustly-provider-service` | `8093` | **IMPLEMENTED (Phase 1A)** |
| `mock-trustly-service` | `8094` | **IMPLEMENTED (Phase 1A)** |
| Shared Redis | `6379` | Existing (shared in Saga stack) |

## Payment Pipeline Contract

### Security & Secrets
- **No hardcoded secrets in repository or git history:** all credentials and signing keys come from fail-fast `${ENV_VAR}` placeholders (no weak defaults in properties files). `.env`, `*.pem`, `*.key`, `*.jks`, `*.p12`, and `target/` are gitignored. **IMPLEMENTED (Phase 1A)**
- **Constant-time HMAC verification:** `MessageDigest.isEqual` replaces plain string `equals`. **IMPLEMENTED (Phase 1A)**
- **Replay protection:** canonical signed payload is `timestamp + "." + nonce + "." + rawBody`; validates `X-Timestamp` within configurable skew window (±5 min) and stores `X-Nonce` in Redis via atomic `SET IF ABSENT` with TTL. **IMPLEMENTED (Phase 1A)**
- **Atomic rate-limit threshold:** Lua `INCR` + conditional `EXPIRE` fixes the count-then-insert parallel race. **IMPLEMENTED (Phase 1A)**
- **Runtime rules as data:** `maxAmount` and `allowedCurrencies` validators plus rule read/update endpoints synced to Redis. **IMPLEMENTED (Phase 1A)**
- **Correlation ID (`X-Trace-Id`):** propagated across filters and `WebClient` calls via MDC. **IMPLEMENTED (Phase 1A)**
- **Zero-downtime HMAC key rotation (`kid` header):** active + previous key grace window. **IMPLEMENTED (Phase 1B)**

### Payment Core, State Machine & Idempotency
- **Monetary precision:** `BigDecimal` (`DECIMAL(19,4)`) everywhere instead of `double`. **IMPLEMENTED (Phase 1A)**
- **Transaction schema:** stores `amount`, `currency`, `email`, `merchantTransactionId` (`UNIQUE`), `idempotencyKey` (`UNIQUE`), `requestHash` (SHA-256 hex), `traceId`, `providerReferenceId`, `redirectUrl`, `status`, `updatedAt`, `expiresAt`, and `@Version`. **IMPLEMENTED (Phase 1A)**
- **Idempotency semantics:** same `merchantTransactionId` or `Idempotency-Key` with matching SHA-256 body hash replays the original response (`200`, `replayed: true`); same key with a different hash returns `409 Conflict`. **IMPLEMENTED (Phase 1A)**
- **Strict state machine:** `CREATED -> PENDING | FAILED`, `PENDING -> APPROVED | FAILED | EXPIRED`, `APPROVED -> REFUNDED`; all other transitions return `409 Conflict`. **IMPLEMENTED (Phase 1A)**
- **Status history audit trail:** every transition persists a `TransactionStatusHistory` row (`fromStatus`, `toStatus`, `reason`, `changedBy`, `traceId`, `createdAt`). **IMPLEMENTED (Phase 1A)**
- **Read endpoints:** `GET /api/payments` (filtered + paginated), `GET /api/payments/{ref}` (detail + history), `GET /api/payments/summary`. **IMPLEMENTED (Phase 1A)**

### Async Reliability, Ledger, Provider Faults & Refunds
- **Immutable double-entry ledger (`LedgerEntry`):** `APPROVED` posts `DEBIT CUSTOMER_CLEARING` / `CREDIT MERCHANT_SETTLEMENT`; `REFUNDED` posts reversing entries with unique `entryGroupKey` and net-zero invariant check. **IMPLEMENTED (Phase 1B)**
- **Idempotent refund endpoint + mock provider `TIMEOUT_AFTER_APPLY`:** mock `POST /refund` honors `Idempotency-Key`, applies refund before simulating timeout; retry returns original `refundId` with single execution count and single reversing ledger entry. **IMPLEMENTED (Phase 1B)**
- **Transactional Outbox for ActiveMQ + real consumer + DLQ + retry:** **IMPLEMENTED (Phase 1B)**
- **Configurable mock provider modes (`SUCCESS`, `DECLINE`, `SLOW`, `ERROR_500`, `TIMEOUT`, `RANDOM`, `TIMEOUT_AFTER_APPLY`):** **IMPLEMENTED (Phase 1B)** (Signed webhook endpoint `POST /api/webhooks/provider` implemented; automated delayed callback sender from mock remains optional trigger.)
- **Stuck-`PENDING` reconciliation job + circuit breaker:** **IMPLEMENTED (Phase 1B)**

## Ticketing / Saga Concurrency & Drift Contract (Prism Phase 2 & Saga)

Core schema, `HoldConfirmService`, `RaceLabDemoService`, `PaymentSagaClient`, and unit tests are **IMPLEMENTED (Phase 2)** in `F:\projects\prism-sentinel-nexus`; real PostgreSQL 16 Testcontainers runs are marked `@Disabled` until Docker Desktop is running:

1. **Strict lock order (deadlock prevention):** every flow (Hold, Expired Hold Re-Acquire, Confirm, Cancel, Background Expiry) reads immutable `seat_id` first if needed, locks `seats` row first (`SELECT ... FOR UPDATE`), then locks `bookings` row(s) (`SELECT ... FOR UPDATE`). Batch expiry processes seats in `ORDER BY seat_id ASC`.
2. **Partial unique index for active bookings:**
   `CREATE UNIQUE INDEX uq_active_booking_per_seat ON bookings (seat_id) WHERE status IN ('HELD', 'CONFIRMED');`
   Plus unique payment binding:
   `CREATE UNIQUE INDEX uq_booking_payment_tx_ref ON bookings (payment_tx_ref) WHERE payment_tx_ref IS NOT NULL;`
   (`@Version` protects concurrent `UPDATE` of the same row; partial unique index protects concurrent `INSERT` of new active booking rows.)
3. **Expired hold re-acquire in the same short transaction:** before inserting a new `HELD` booking, expire stale `HELD` rows (`expires_at <= clock_timestamp() RETURNING id`), release `seats` (`status = 'AVAILABLE', current_booking_id = NULL, version = version + 1 WHERE id = ? AND status = 'HELD' AND current_booking_id = :expiredBookingId`), and write `HOLD_EXPIRED` to the outbox.
4. **Atomic late-confirm with `SELECT ... FOR UPDATE` + `clock_timestamp()`:**
   - First lock `seats` then `bookings` with `SELECT ... FOR UPDATE` (prevents Postgres `EvalPlanQual` re-evaluation issues on `clock_timestamp()`).
   - Execute confirm in a **separate statement**:
     `UPDATE bookings SET status = 'CONFIRMED', payment_tx_ref = :txRef, confirmed_at = clock_timestamp(), version = version + 1 WHERE id = :bookingId AND status = 'HELD' AND expires_at > clock_timestamp()`.
   - Always keep transactions strictly short (no HTTP, Kafka, Redis lock wait, or sleep inside `@Transactional`).
   - If `updated == 1`: update `seats` to `CONFIRMED` in the same transaction and insert `BOOKING_CONFIRMED` outbox event.
   - Policy after `expires_at`: strict expiry (never confirm past `expires_at` even if the seat appears free).
5. **Duplicate success webhook handling:** if confirm update returns `0` rows, re-read the locked `bookings` row. If `status == 'CONFIRMED'` and `payment_tx_ref` matches the webhook `txRef`, return **idempotent no-op `200`** with **zero refund**.
6. **Conflict refund policy:** only non-matching `0`-row confirm outcomes create a unique `drift_incidents` row `(booking_id, payment_tx_ref, incident_type)` and trigger **idempotent auto-refund** (`idempotency_key = "refund:" + paymentTxRef`). If refund fails after bounded retries, move incident to `MANUAL_REVIEW`.
7. **Tiered drift handling:**
   - Derived read model (Postgres -> Elasticsearch): safe idempotent auto-rebuild with version/timestamp guard.
   - Cross-domain (Booking DB <-> Payment DB): never silently overwrite; use explicit state-guarded confirmation/compensation or `MANUAL_REVIEW`.
8. **True monotonic fencing token:** `last_fencing_token BIGINT NOT NULL DEFAULT 0` (sourced from Postgres sequence `nextval` so Redis restarts cannot regress tokens). Checked in DB write: `WHERE id = ? AND last_fencing_token < :token`.
9. **Throwaway `demo_unguarded` schema for Race Lab:** `public` schema always retains `uq_active_booking_per_seat`, `@Version`, and `last_fencing_token`. `demo_unguarded` isolates `NO_GUARDS` and `FENCING_ONLY` (version check disabled) demonstrations.
