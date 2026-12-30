# Runbook: Payment Pipeline Triage & Recovery

## Service Chain
1. `payment-validation-service` (`:8081`) — HMAC-SHA256 client auth, Redis dynamic rules, MySQL (`payment_validation_db`)
2. `payment-processing-service` (`:8082`) — RSA internal verification, payment lifecycle in MySQL (`payment_processing_db`), ActiveMQ producer
3. `trustly-provider-service` (`:8083`) — Provider adapter, raw payload audit logs in MongoDB (`trustly_audit_logs`)
4. `mock-trustly-service` (`:8084`) — Simulated external provider API

## Step 1: Verify Processes & Backing Stores
```bash
bash scripts/health-check.sh
docker compose ps
```

## Step 2: Symptom-Based Triage

### HTTP 401 / 403 on `payment-validation-service` (`:8081`)
- Verify client request HMAC-SHA256 signature calculation matches the raw body and configured shared secret (`client.hmac.secret`).
- Check system clock drift if timestamp validation is enabled.

### HTTP 429 Too Many Requests
- Threshold rule triggered (`payment.validation.threshold.attempts` within `payment.validation.threshold.hours`).
- Confirm Redis cache status:
  ```bash
  docker exec -it redis-cache redis-cli ping
  ```
- Inspect recent audit records in `payment_validation_db` (persisted via independent `REQUIRES_NEW` transaction).

### Payments Stuck in `PENDING` / Missing Status Notifications
1. Check `payment-processing-service` (`:8082`) connectivity to `trustly-provider-service` (`:8083`) and `mock-trustly-service` (`:8084`).
2. Check raw provider payloads and errors in MongoDB (`trustly_audit_logs`).
3. Verify ActiveMQ broker (`:61616`) and web console (`http://localhost:8161`) for queue depth and stalled consumers.

### MySQL Connection Failures
```bash
docker inspect --format='{{.State.Health.Status}}' mysql-payment-db
docker logs --tail 50 mysql-payment-db
```

## Step 3: Safe Restart & Verification
1. Restart unhealthy infrastructure container: `docker compose restart <service>`.
2. Re-run `bash scripts/health-check.sh` and confirm exit code `0`.
3. Send a test payment request via Postman collection (`elos-payment-api.postman_collection.json`) and verify end-to-end state transition and ActiveMQ message delivery.
