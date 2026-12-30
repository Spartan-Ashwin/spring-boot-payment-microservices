# Distributed Payment Processing Microservices

Four-service payment pipeline built with Java 21, Spring Boot 3.5, MySQL 8.0, Redis 7, MongoDB 7.0, and ActiveMQ Classic 5.18.6. Covers layered request security, idempotent processing and refunds, a strict payment state machine, double-entry ledger accounting, transactional async messaging, circuit breaking, and reconciliation.

## 1. Problem Statement

### The Problem
Payment systems fail quietly and expensively when treated as simple pass-through APIs:
1. **Weak perimeter security:** Plain string signature checks leak timing information, unsigned timestamps/nonces allow replay attacks, and hardcoded credentials leak into git history.
2. **Duplicate charges and invalid state transitions:** Without idempotency keys and a state machine, client retries create duplicate transactions and admin endpoints can flip a `FAILED` payment straight to `APPROVED`.
3. **Partial failures and unmonitored async queues:** A slow external provider holds threads open and leaves payments stuck in `CREATED` or `PENDING`. A timeout *after* the provider already applied a refund risks double-refunding on retry.

### How I Arrived at This Problem Statement
The original version of this repository already had clean service separation (`validation -> processing -> provider -> mock`) plus HMAC/RSA signing and MongoDB logging, but reviewing the actual code surfaced serious gaps: plain `.equals()` in `HmacUtil`, hardcoded HMAC and database secrets, `double` for money, no `amount`/`email`/`currency` columns on `Transaction`, no read endpoints, no idempotency, an unconstrained `AdminController`, an ActiveMQ queue with no consumer, and a mock provider that always returned `SUCCESS`. I reworked the pipeline to close each gap so every failure scenario can be tested, observed, and explained with real evidence.

---

## 2. Tech Stack and Rationale

| Layer | Choice | Why Selected (and Trade-offs) |
|---|---|---|
| Runtime & Services | Java 21, Spring Boot 3.5.5 | Clean REST/JMS ecosystem with strict typing (`BigDecimal` for money) and fast local iteration across four focused services. |
| Core Ledger / Tx Store | MySQL 8.0 (JPA + `@Version`) | ACID transactions, unique constraints on `merchantTransactionId`/`idempotencyKey`/`refundIdempotencyKey`, and strict relational auditability. |
| Rate Limit & Nonce Store | Redis 7 | Atomic Lua `INCR + EXPIRE` eliminates the count-then-insert rate-limit race; `SET IF ABSENT` with TTL blocks replayed nonces in O(1). |
| Provider Audit Logs | MongoDB 7.0 | Flexible document storage for heterogeneous raw third-party request/response payloads alongside `traceId` and latency metrics. |
| Async Messaging | ActiveMQ Classic 5.18.6 | Point-to-point queue semantics (`payment-status-updates`) with DLQ routing for notification delivery decoupled from checkout latency. |
| Security | HMAC-SHA256 (`MessageDigest.isEqual`) + RSA + `X-Key-Id` | Asymmetric internal signing separates public client trust from core processing trust; `kid` enables zero-downtime secret rotation. |
| Resilience & CI | Transactional Outbox, Circuit Breaker, Reconciliation Job, GitHub Actions | Guarantees status updates and notifications commit together, sheds traffic when providers degrade, and resolves stuck `PENDING` payments. |

---

## 3. High-Level Design

```mermaid
flowchart LR
    Client["Client / Demo Gateway BFF (8090)"] -->|"HMAC-SHA256 + X-Timestamp + X-Nonce + X-Key-Id"| Val["payment-validation-service (8091)"]
    Val --> Redis["Redis 7\nNonce Store + Lua Rate Limit + Dynamic Rules"]
    Val --> MySQLV["MySQL\npayment_validation_db (REQUIRES_NEW attempts)"]
    Val -->|"RSA X-Signature + X-Trace-Id + Idempotency-Key"| Proc["payment-processing-service (8092)"]
    Proc --> MySQLP["MySQL\npayment_processing_db\ntransactions, history, ledger, refunds, outbox"]
    Proc -->|"Circuit Breaker + Timeout"| Prov["trustly-provider-service (8093)"]
    Prov --> Mongo["MongoDB 7.0\napi_logs (raw payload, traceId, latencyMs)"]
    Prov --> Mock["mock-trustly-service (8094)\nFault Modes + Idempotent /refund"]
    Proc -- "Outbox Publisher" --> AMQ["ActiveMQ 5.18.6\npayment-status-updates"]
    AMQ --> Consumer["PaymentNotificationConsumer\nDedupe + DLQ + Replay"]
    Mock -. "Signed Webhook" .-> Proc
```

### How This Solves the Problem
- **Defense in depth:** Public clients authenticate with constant-time HMAC over `timestamp.nonce.body`, while internal calls to core processing verify RSA signatures. Secrets live strictly in fail-fast environment placeholders (never committed).
- **Idempotency end-to-end:** Both payment initiation (SHA-256 request payload hash) and refunds (`Idempotency-Key` enforced in both `payment-processing-service` and `mock-trustly-service`) safely absorb network retries and `TIMEOUT_AFTER_APPLY` failures.
- **No lost events or unrecoverable states:** Status transitions, `TransactionStatusHistory`, double-entry `LedgerEntry` rows, and `PaymentOutboxEvent` rows commit atomically. Stuck `PENDING` rows are swept by `PaymentReconciliationJob`.

---

## 4. Demo (GIF / Video)

- **Recorded walkthrough:** `[ADD_DEMO_GIF_OR_VIDEO_URL_AFTER_RECORDING]`
- **Interactive Security & Provider Lab:** Run via `F:\projects\demo-gateway` (`8090`) and `F:\projects\demo-console` (`5173`) so the browser never touches HMAC secrets.
- **Recommended walkthrough:** Create a payment twice with the same `Idempotency-Key` (confirm replay vs `409` on altered amount), run all Security Lab attacks (`401`), switch mock provider to `TIMEOUT_AFTER_APPLY` and retry a refund (`executionCount=1`), inspect MongoDB logs with the same `traceId`, and trigger DLQ replay.

---

## 5. Low-Level Design

### 5.1 State Machine (`PaymentStateMachine.java`)

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> PENDING
    CREATED --> FAILED
    PENDING --> APPROVED
    PENDING --> FAILED
    PENDING --> EXPIRED
    APPROVED --> REFUNDED
    FAILED --> [*]
    EXPIRED --> [*]
    REFUNDED --> [*]
```

Any transition outside this table throws `InvalidStateTransitionException` and returns `HTTP 409 Conflict`.

### 5.2 Core Data Model (`payment-processing-service`)

| Table | Key Constraints & Columns | Purpose |
|---|---|---|
| `transactions` | `UNIQUE(merchantTransactionId)`, `UNIQUE(transactionReferenceId)`, `UNIQUE(idempotencyKey)`, `requestHash (SHA-256)`, `amount DECIMAL(19,4)`, `currency`, `email`, `status`, `traceId`, `@Version` | Authoritative payment state with precision money and payload-hash idempotency. |
| `transaction_status_history` | `transactionReferenceId`, `fromStatus`, `toStatus`, `reason`, `changedBy`, `traceId`, `createdAt` | Immutable audit trail powering payment timelines. |
| `ledger_entries` | `UNIQUE(entryGroupKey, accountCode, direction)`, `amount DECIMAL(19,4)` | Double-entry accounting (`DEBIT CUSTOMER_CLEARING` / `CREDIT MERCHANT_SETTLEMENT` on approval; reversed on refund; net balance `0`). |
| `refund_records` | `UNIQUE(idempotencyKey)`, `UNIQUE(transactionReferenceId)`, `providerRefundId`, `status` (`PENDING`/`COMPLETED`/`MANUAL_REVIEW`) | Prevents duplicate refunds across webhook and reconciler races. |
| `payment_outbox_events` | `UNIQUE(eventId)`, `status` (`PENDING`/`PUBLISHED`/`FAILED`), `attempts`, `nextAttemptAt` | Guarantees ActiveMQ notification publishing survives broker outages. |
| `notification_records` | `UNIQUE(eventId)`, `deliveryStatus` | Idempotent ActiveMQ consumer deduplication. |

### 5.3 Service Ports and Key Endpoints

| Service | Port | Key Endpoints |
|---|---|---|
| `payment-validation-service` | `8091` | `POST /api/validate/payment`, `GET/PUT /api/validate/rules`, `POST /api/validate/rules/refresh` |
| `payment-processing-service` | `8092` | `POST /api/process/payment`, `GET /api/payments`, `GET /api/payments/{ref}`, `GET /api/payments/summary`, `POST /api/payments/{ref}/refund`, `GET /api/payments/{ref}/ledger`, `POST /api/webhooks/provider`, `POST /api/admin/reconcile-now`, `GET /api/admin/outbox`, `GET /api/admin/messaging`, `GET /api/admin/circuit-breaker` |
| `trustly-provider-service` | `8093` | `POST /api/provider/trustly/initiate`, `POST /api/provider/trustly/refund`, `GET /api/provider/trustly/status/{ref}`, `GET /api/provider/logs/{txRef}` |
| `mock-trustly-service` | `8094` | `POST /deposit`, `POST /refund` (`Idempotency-Key` enforced), `GET /status/{ref}`, `POST /admin/mode`, `GET /admin/refunds`, `GET /admin/stats` |

### 5.4 Security Contract (`HmacFilter.java` + `ThresholdValidator.java`)
- Canonical signed payload: `X-Timestamp + "." + X-Nonce + "." + rawBody`.
- Verification uses `MessageDigest.isEqual` (constant-time byte comparison).
- `X-Nonce` is recorded in Redis (`SET IF ABSENT` with TTL) **only after** HMAC verification succeeds, so unauthenticated callers cannot exhaust Redis or burn valid nonces.
- `X-Key-Id` supports active and previous secrets simultaneously during rotation; unknown key IDs return `401 UNKNOWN_KEY_ID`.
- Per-email rate limiting uses a single Redis Lua script (`INCR`, then `EXPIRE` when `count == 1`).

### 5.5 Verification Results (`2026-12-31`)
- **Unit tests (20/20 passed):**
  - `payment-validation-service`: `8/8` (`HmacUtilTest`, `HmacFilterTest` including `kid` rotation and nonce-burn prevention).
  - `payment-processing-service`: `10/10` (`PaymentStateMachineTest`, `RequestHashUtilTest`, `PaymentProcessingServiceTest`, `LedgerServiceTest`, `ProviderCircuitBreakerTest`).
  - `mock-trustly-service`: `2/2` (`MockTrustlyControllerTest` including `TIMEOUT_AFTER_APPLY`).
- **Live Docker verification:**
  - Redis 7 Lua script: requests `1..5` -> `200 ALLOW`, `6..8` -> `429 REJECT`, `TTL=3599s`.
  - Live Security Lab attacks against `8091`: `WRONG_HMAC`, `MISSING_HMAC`, `TAMPERED_BODY`, and `OLD_TIMESTAMP` all returned `HTTP 401` with structured JSON error codes.
  - Live `payment-processing-service` (`8092`) booted against MySQL `8.0` (`3307`) and ActiveMQ `5.18.6` (`circuitBreaker=CLOSED`, `outbox pending=0`).
  - Live `trustly-provider-service` (`8093`) -> `mock-trustly-service` (`8094`) -> MongoDB `7.0`: persisted both `DEPOSIT` (`494 ms`) and `REFUND` (`22 ms`) with `traceId=trace-mongo-e2e-1`.
  - Live HTTP `TIMEOUT_AFTER_APPLY` refund test: first call `replayed=false`, retry same key `replayed=true` (identical `refundId`), `executionCount=1`.
- **RSA note:** `*.pem` files are intentionally gitignored. Place local `merchant_private_key.pem` (validation) and `merchant_public_key.pem` (processing) in `src/main/resources/` when running the live HMAC -> RSA hop (`BAD_RSA` returns `500` until those local keys are mounted).

---

## 6. Challenges and How I Overcame Them

1. **Closing the "money refunded, response timed out" blind spot:**
   Testing a normal `500` error is easy, but real payment bugs happen when a provider applies a refund and the TCP response times out before the caller sees it. I built an explicit `TIMEOUT_AFTER_APPLY` mode in `mock-trustly-service` that persists the refund keyed by `Idempotency-Key` *before* sleeping past the client timeout, then auto-resets so the retry proves single execution (`executionCount=1`, identical `refundId`, net-zero ledger balance).

2. **Preventing unauthenticated nonce-flooding in replay protection:**
   A naive `HmacFilter` checks and stores `X-Nonce` in Redis before verifying the signature. That lets an unauthenticated caller burn valid nonces or fill Redis memory with random headers. Moving `nonceStore.claimNonce()` strictly *after* constant-time `MessageDigest.isEqual` verification ensures Redis only stores nonces from authenticated clients.

3. **Fixing the check-then-insert rate-limit race:**
   The original `ThresholdValidator` ran a `COUNT(*)` query and relied on a later insert to record the attempt, allowing parallel requests at attempt 5 to slip through together. Replacing it with a single Redis Lua script (`INCR` + conditional `EXPIRE` on first increment) makes check-and-increment atomic across all threads and service instances.

4. **Handling secrets cleanly before the first commit:**
   Before initializing the git repository, I scanned every file and replaced hardcoded HMAC, MySQL, ActiveMQ, and Postman secrets with fail-fast `${ENV_VAR}` placeholders (no weak defaults), ignored `.env` and `*.pem`/`*.key` files, and committed `.env.example` instead. That kept secrets completely out of git history.

5. **Environment collisions and container quirks on Windows ARM64:**
   A local Windows MySQL Server 8.4 instance already bound port `3306`, so live Docker verification mapped MySQL to `3307:3306` via `SPRING_DATASOURCE_URL`. `mongo:6.0` stalled during a containerd layer commit on ARM64, so switching to `mongo:7.0` resolved the pull and verified MongoDB audit logging cleanly. `payment-validation-service\mvnw.cmd` hung without output on Windows, so Maven runs used `payment-processing-service\mvnw.cmd` with a clean `F:\m2\repository` cache after a truncated cached POM on `C:` broke resolution.

---

## CI, Health Checks & Runbooks
- GitHub Actions CI: [`.github/workflows/ci.yml`](./.github/workflows/ci.yml) (JDK 21 matrix across all 4 services, Maven cache, dummy env values only, skipped-test step summary, no deploy step).
- Design contract: [`docs/DESIGN_CONTRACT.md`](./docs/DESIGN_CONTRACT.md)
- Health check & triage runbook: [`scripts/health-check.sh`](./scripts/health-check.sh), [`docs/runbooks/payment-pipeline-triage.md`](./docs/runbooks/payment-pipeline-triage.md)
