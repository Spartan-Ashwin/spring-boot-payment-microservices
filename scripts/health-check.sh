#!/usr/bin/env bash
set -euo pipefail

# Health check for Spring Boot Payment Microservices and backing infrastructure.
# Exits 0 when all checked endpoints respond, or 1 if any check fails.

FAILURES=0

check_tcp() {
  local name="$1"
  local host="$2"
  local port="$3"

  if (echo >"/dev/tcp/${host}/${port}") >/dev/null 2>&1; then
    printf "[OK]   %-30s %s:%s (TCP reachable)\n" "$name" "$host" "$port"
  else
    printf "[FAIL] %-30s %s:%s (TCP unreachable)\n" "$name" "$host" "$port"
    FAILURES=$((FAILURES + 1))
  fi
}

check_http() {
  local name="$1"
  local url="$2"
  local code

  code="$(curl -s -o /dev/null -w "%{http_code}" --max-time 3 "$url" || true)"
  if [[ "$code" =~ ^[234][0-9]{2}$ ]]; then
    printf "[OK]   %-30s %s (HTTP %s)\n" "$name" "$url" "$code"
  else
    printf "[FAIL] %-30s %s (HTTP %s)\n" "$name" "$url" "${code:-ERR}"
    FAILURES=$((FAILURES + 1))
  fi
}

echo "=== Payment Microservices (Ports) ==="
check_tcp "payment-validation-service" "localhost" "8081"
check_tcp "payment-processing-service" "localhost" "8082"
check_tcp "trustly-provider-service"   "localhost" "8083"
check_tcp "mock-trustly-service"       "localhost" "8084"

echo ""
echo "=== Backing Infrastructure ==="
check_tcp  "mysql-payment-db"           "localhost" "3306"
check_tcp  "redis-cache"                "localhost" "6379"
check_tcp  "mongodb-logs"               "localhost" "27017"
check_tcp  "activemq-broker (JMS)"      "localhost" "61616"
check_http "activemq-console (Web)"     "http://localhost:8161"

echo ""
if [[ "$FAILURES" -gt 0 ]]; then
  echo "Result: ${FAILURES} check(s) FAILED."
  exit 1
fi

echo "Result: All checks PASSED."
