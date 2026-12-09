#!/usr/bin/env bash
set -euo pipefail

API="${PAYFLOW_API:-http://localhost:8080}"
RAIL="${PAYFLOW_RAIL:-http://localhost:8081}"
AUTH="${PAYFLOW_AUTH:-operator:operator-local}"
SOURCE="00000000-0000-0000-0000-000000000101"
DESTINATION="00000000-0000-0000-0000-000000000201"
DEMO_TAG="$(date +%s)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "${TMP_DIR}"' EXIT

request_payment() {
  local key="$1" amount="$2"
  curl --fail --silent --user "$AUTH" -H 'Content-Type: application/json' -H "Idempotency-Key: $key" \
    -d "{\"sourceAccountId\":\"$SOURCE\",\"destinationAccountId\":\"$DESTINATION\",\"amount\":\"$amount\",\"currency\":\"INR\"}" \
    "$API/api/v1/payments"
}

json_value() { python3 -c "import json,sys; print(json.load(sys.stdin)$1)"; }

wait_for_status() {
  local id="$1" expected="$2"
  for _ in {1..30}; do
    local status
    status="$(curl --fail --silent --user "$AUTH" "$API/api/v1/payments/$id" | json_value "['status']")"
    if [[ "$status" == "$expected" ]]; then return 0; fi
    sleep 1
  done
  echo "Payment $id did not reach $expected" >&2
  return 1
}

echo "1. Successful payment"
SUCCESS_JSON="$(request_payment "demo-success-$DEMO_TAG" "100.00")"
SUCCESS_ID="$(printf '%s' "$SUCCESS_JSON" | json_value "['payment']['id']")"
wait_for_status "$SUCCESS_ID" COMMITTED
curl --fail --silent --user "$AUTH" "$API/api/v1/payments/$SUCCESS_ID/ledger" >"$TMP_DIR/ledger.json"
python3 - "$TMP_DIR/ledger.json" <<'PY_CHECK'
import json, sys
from decimal import Decimal
entries = json.load(open(sys.argv[1], encoding="utf-8"))
assert len(entries) == 3, "Expected three payment ledger entries"
debits = sum(Decimal(str(e["amount"])) for e in entries if e["direction"] == "DEBIT")
credits = sum(Decimal(str(e["amount"])) for e in entries if e["direction"] == "CREDIT")
assert debits == credits, "Payment journal is unbalanced"
print(json.dumps(entries, indent=2))
PY_CHECK

echo "2. Same key returns the original payment"
REPEAT_ID="$(request_payment "demo-success-$DEMO_TAG" "100.00" | json_value "['payment']['id']")"
test "$SUCCESS_ID" = "$REPEAT_ID"

echo "3. Reverse the committed payment"
curl --fail --silent --user "$AUTH" -X POST -H "Idempotency-Key: demo-reversal-$DEMO_TAG" "$API/api/v1/payments/$SUCCESS_ID/reversals" | python3 -m json.tool

echo "4. Concurrent spending"
request_payment "demo-concurrent-a-$DEMO_TAG" "6000.00" >"$TMP_DIR/a.json" &
PID_A=$!
request_payment "demo-concurrent-b-$DEMO_TAG" "6000.00" >"$TMP_DIR/b.json" &
PID_B=$!
wait "$PID_A" "$PID_B"
python3 -m json.tool "$TMP_DIR/a.json"
python3 -m json.tool "$TMP_DIR/b.json"
CONCURRENT_ID="$(python3 - "$TMP_DIR/a.json" "$TMP_DIR/b.json" <<'PY'
import json, sys
payments = [json.load(open(path, encoding="utf-8"))["payment"] for path in sys.argv[1:]]
assert sorted(p["status"] for p in payments) == ["REJECTED", "SENT"], "Expected exactly one accepted concurrent payment"
print(next(p["id"] for p in payments if p["status"] == "SENT"))
PY
)"
wait_for_status "$CONCURRENT_ID" COMMITTED

echo "5. Timeout keeps funds reserved"
curl --fail --silent -X POST "$RAIL/demo/next-result/TIMEOUT" >/dev/null
UNKNOWN_JSON="$(request_payment "demo-unknown-$DEMO_TAG" "10.00")"
UNKNOWN_ID="$(printf '%s' "$UNKNOWN_JSON" | json_value "['payment']['id']")"
wait_for_status "$UNKNOWN_ID" UNKNOWN
curl --fail --silent --user "$AUTH" "$API/api/v1/accounts/$SOURCE/balance" | python3 -m json.tool

echo "6. Matching statement resolves UNKNOWN"
TODAY="$(date -u +%F)"
printf 'external_payment_id,amount,currency,external_status,settlement_date\n%s,6000.00,INR,SUCCESS,%s\n%s,10.00,INR,SUCCESS,%s\n' "$CONCURRENT_ID" "$TODAY" "$UNKNOWN_ID" "$TODAY" >"$TMP_DIR/match.csv"
curl --fail --silent --user "$AUTH" -F "file=@$TMP_DIR/match.csv" "$API/api/v1/reconciliation-runs" | python3 -m json.tool
wait_for_status "$UNKNOWN_ID" COMMITTED

echo "7. Amount mismatch creates a break"
printf 'external_payment_id,amount,currency,external_status,settlement_date\n%s,6000.00,INR,SUCCESS,%s\n%s,11.00,INR,SUCCESS,%s\n' "$CONCURRENT_ID" "$TODAY" "$UNKNOWN_ID" "$TODAY" >"$TMP_DIR/mismatch.csv"
curl --fail --silent --user "$AUTH" -F "file=@$TMP_DIR/mismatch.csv" "$API/api/v1/reconciliation-runs" | python3 -m json.tool

echo "8. Outbox recovery after Kafka restart"
docker compose stop kafka >/dev/null
OUTBOX_JSON="$(request_payment "demo-outbox-$DEMO_TAG" "5.00")"
OUTBOX_ID="$(printf '%s' "$OUTBOX_JSON" | json_value "['payment']['id']")"
printf '%s' "$OUTBOX_JSON" | python3 -m json.tool
docker compose start kafka >/dev/null
wait_for_status "$OUTBOX_ID" COMMITTED

echo "9. Settlement"
WINDOW_JSON="$(curl --fail --silent --user "$AUTH" -H 'Content-Type: application/json' -d "{\"businessDate\":\"$TODAY\",\"currency\":\"INR\"}" "$API/api/v1/settlement-windows")"
WINDOW_ID="$(printf '%s' "$WINDOW_JSON" | json_value "['id']")"
curl --fail --silent --user "$AUTH" -X POST "$API/api/v1/settlement-windows/$WINDOW_ID/close" | python3 -m json.tool

echo "10. Final checks"
curl --fail --silent "$API/actuator/health" | python3 -m json.tool
curl --fail --silent --user "$AUTH" "$API/api/v1/balance-reconciliation" | python3 -c 'import json,sys; differences=json.load(sys.stdin); assert differences == [], "Ledger and stored balances differ"; print(json.dumps(differences))' 
echo "Open $API/ for the operations page and $API/actuator/prometheus for metrics."
