#!/usr/bin/env python3
"""Load test for a local PayFlow stack. Needs Docker Compose services `postgres` and `kafka` to be running.

Reports request latency and end-to-end completion separately, because POST only accepts a payment.
Exits with an error if a payment is lost or balances do not match the ledger.
"""
import argparse
import base64
import http.client
import json
import subprocess
import sys
import threading
import time
import uuid
from collections import Counter
from urllib.parse import urlparse

OPENING_BALANCE = 100_000_000


def compose(*command, stdin=None):
    result = subprocess.run(["docker", "compose", "exec", "-T", *command], input=stdin, capture_output=True, text=True)
    return result.returncode, result.stdout, result.stderr


def sql(query):
    code, out, err = compose("postgres", "psql", "-U", "payflow", "-d", "payflow", "-qtA", "-v", "ON_ERROR_STOP=1", "-1", stdin=query)
    if code:
        sys.exit(f"SQL failed: {err}")
    return out.strip()


def create_accounts(pairs):
    """Adds funded accounts with a balanced opening journal, as the first migration does for the demo accounts."""
    ids = [(str(uuid.uuid4()), str(uuid.uuid4())) for _ in range(pairs)]
    flat = [account for pair in ids for account in pair]
    journal = uuid.uuid4()
    total = OPENING_BALANCE * len(flat)
    accounts = ",".join(f"('{a}','00000000-0000-0000-0000-0000000000a1','LOAD_TEST','INR',{OPENING_BALANCE},0)" for a in flat)
    credits = ",".join(f"(gen_random_uuid(),'{journal}','{a}','CREDIT',{OPENING_BALANCE},'INR',now())" for a in flat)
    sql(f"""
        INSERT INTO accounts(id, participant_id, name, currency, balance, reserved_balance) VALUES {accounts};
        UPDATE accounts SET balance = balance - {total}, version = version + 1 WHERE name = 'SYSTEM_EQUITY';
        INSERT INTO journal_transactions(id, payment_id, type, created_at) VALUES ('{journal}', NULL, 'OPENING', now());
        INSERT INTO ledger_entries(id, journal_id, account_id, direction, amount, currency, created_at) VALUES
        (gen_random_uuid(),'{journal}','00000000-0000-0000-0000-000000000998','DEBIT',{total},'INR',now()),{credits};""")
    return ids


def percentile(values, fraction):
    return sorted(values)[min(len(values) - 1, int(len(values) * fraction))] * 1000


def run_clients(urls, workers, seconds, make_request):
    latencies, statuses, lock = [], Counter(), threading.Lock()
    deadline = time.perf_counter() + seconds

    def client(number):
        target = urlparse(urls[number % len(urls)])
        connection = http.client.HTTPConnection(target.hostname, target.port, timeout=30)
        mine, seen, count = [], Counter(), 0
        while time.perf_counter() < deadline:
            request = make_request(number, count)
            count += 1
            started = time.perf_counter()
            try:
                connection.request(*request)
                response = connection.getresponse()
                response.read()
                seen[response.status] += 1
            except (OSError, http.client.HTTPException) as error:
                seen[type(error).__name__] += 1
                connection.close()
            mine.append(time.perf_counter() - started)
        with lock:
            latencies.extend(mine)
            statuses.update(seen)

    started = time.perf_counter()
    threads = [threading.Thread(target=client, args=(n,)) for n in range(workers)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    elapsed = time.perf_counter() - started
    print(f"  requests={len(latencies)} statuses={dict(statuses)} rate={len(latencies) / elapsed:.1f}/s "
          f"p50={percentile(latencies, .5):.0f}ms p95={percentile(latencies, .95):.0f}ms p99={percentile(latencies, .99):.0f}ms")
    return statuses


def count_duplicates(tag):
    _, out, _ = compose("kafka", "/opt/kafka/bin/kafka-console-consumer.sh", "--bootstrap-server", "localhost:9092",
                        "--topic", "payflow.payment.requested", "--from-beginning", "--timeout-ms", "5000")
    events = Counter(e["eventId"] for e in map(json.loads, out.splitlines()) if e["correlationId"].startswith(tag))
    return len(events), sum(events.values()) - len(events)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--url", action="append", help="repeat for several service copies")
    parser.add_argument("--auth", default="operator:operator-local")
    parser.add_argument("--pairs", type=int, default=20, help="account pairs; 1 makes every payment use the same accounts")
    parser.add_argument("--workers", type=int, default=16)
    parser.add_argument("--seconds", type=int, default=15)
    parser.add_argument("--reads", action="store_true", help="measure the cost of a login instead")
    args = parser.parse_args()
    urls = args.url or ["http://localhost:8080"]
    headers = {"Authorization": "Basic " + base64.b64encode(args.auth.encode()).decode(), "Content-Type": "application/json"}

    if args.reads:
        account = "/api/v1/accounts/00000000-0000-0000-0000-000000000101"
        # The health check is public, but a password is still checked when one is sent.
        for name, path, sent in (("health check without a login", "/actuator/health", {}),
                                 ("health check with a login", "/actuator/health", headers),
                                 ("account read with a login", account, headers)):
            print(name)
            run_clients(urls, args.workers, args.seconds, lambda n, i: ("GET", path, None, sent))
        return

    pairs = create_accounts(args.pairs)
    tag = f"load-{uuid.uuid4()}"

    def payment(number, count):
        source, destination = pairs[(number + count) % len(pairs)]
        body = json.dumps({"sourceAccountId": source, "destinationAccountId": destination, "amount": "10.00", "currency": "INR"})
        return "POST", "/api/v1/payments", body, {**headers, "Idempotency-Key": f"{tag}-{number}-{count}"}

    print(f"payments: copies={len(urls)} pairs={args.pairs} workers={args.workers} seconds={args.seconds}")
    started = time.perf_counter()
    accepted = run_clients(urls, args.workers, args.seconds, payment)[202]

    outcomes = {}
    while time.perf_counter() - started < args.seconds + 120:
        rows = sql(f"SELECT status, count(*) FROM payments WHERE idempotency_key LIKE '{tag}%' GROUP BY status;")
        outcomes = {status: int(count) for status, count in (row.split("|") for row in rows.splitlines())}
        if "SENT" not in outcomes:
            break
        time.sleep(.5)
    finished = time.perf_counter() - started
    print(f"  outcomes={outcomes} all finished after {finished:.1f}s = {outcomes.get('COMMITTED', 0) / finished:.1f} completed/s")

    sent, duplicates = count_duplicates(tag)
    print(f"  payment events={sent} duplicate sends={duplicates}")

    target = urlparse(urls[0])
    connection = http.client.HTTPConnection(target.hostname, target.port, timeout=30)
    connection.request("GET", "/api/v1/balance-reconciliation", headers=headers)
    differences = json.loads(connection.getresponse().read())
    print(f"  balance differences={len(differences)}")
    if differences or outcomes != {"COMMITTED": accepted}:
        sys.exit("FAILED: payments or balances are not as expected")


if __name__ == "__main__":
    main()
