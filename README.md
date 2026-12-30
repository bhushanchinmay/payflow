# PayFlow

PayFlow is a backend-first banking demo for account-to-account payments. It focuses on the hard parts that small wallet demos often skip: reserved funds, uncertain rail results, balanced and immutable ledger entries, idempotency, recovery, settlement, and reconciliation.

## What is included

- Java 21 and Spring Boot 3.5
- PostgreSQL 16 as the source of truth
- Kafka in KRaft mode with a transactional outbox and idempotent consumers
- A modular `payment-service` and a small `rail-simulator`
- INR payments with a fixed, versioned fee policy
- Reversals with compensating ledger entries
- Settlement windows and zero-sum participant positions
- Deterministic CSV reconciliation and versioned break resolution
- HTTP Basic roles, Prometheus metrics, OpenAPI, tests, and a read-only operations page

## Run locally

Requirements: Docker Desktop and Docker Compose. The test suite also needs Java 21, Maven, and Python 3.

```bash
COMPOSE_PROJECT_NAME=payflow-live docker compose up --build -d
```

Then open:

- Operations page: <http://localhost:8080/>
- Swagger UI: <http://localhost:8080/swagger-ui.html>
- Prometheus metrics: <http://localhost:8080/actuator/prometheus>

Local credentials default to:

| Role | Username | Password |
|---|---|---|
| Operator | `operator` | `operator-local` |
| Auditor | `auditor` | `auditor-local` |

Set `OPERATOR_USERNAME`, `OPERATOR_PASSWORD`, `AUDITOR_USERNAME`, and `AUDITOR_PASSWORD` before starting Compose to replace them.

## Demo accounts

| Account | ID | Opening balance |
|---|---|---:|
| BANK_A_DEMO | `00000000-0000-0000-0000-000000000101` | INR 10,000.00 |
| BANK_B_DEMO | `00000000-0000-0000-0000-000000000201` | INR 10,000.00 |
| FEE_REVENUE | `00000000-0000-0000-0000-000000000999` | INR 0.00 |

Opening balances have balanced opening ledger entries, so the balance projection can be checked from the first startup.

## Core guarantees

- Amounts have no more than two decimal places and version 1 accepts only INR.
- Account rows are locked in sorted ID order before funds change.
- A payment or reversal idempotency key creates at most one record.
- A journal transaction is accepted only when total debits equal total credits.
- Ledger and audit records have no application update or delete path.
- Business changes and outgoing events are stored in one database transaction.
- Kafka delivery is at least once. Processed event IDs prevent a second financial effect.
- A rail timeout moves a payment to `UNKNOWN` and keeps the reservation.
- Reusing a request key with a different instruction is rejected.
- The rail simulator stores results in its local Docker volume before publishing them, preserving the result across restarts.
- Settlement uses posted payment and reversal entries. Unresolved payments block close, and closed UTC days reject new postings.
- A recurring reconciliation difference stays visible in each run and can reopen a resolved break.
- PostgreSQL rejects updates and deletes of ledger entries, journals, audit records, and resolution history.

## Project map

```text
payment-service/   payment, accounts, ledger, outbox, settlement, reconciliation, API, UI
rail-simulator/    consumes payment requests and returns success, rejection, or timeout
docs/              architecture, demo, and decision record
scripts/demo.sh    repeatable local demonstration
scripts/verify.sh  full test suite, fails if any test is skipped
tools/demo-video/  records the demo video
```

Run tests with `./scripts/verify.sh`. PostgreSQL integration tests use Testcontainers. Plain `mvn verify` skips them when Docker is unreachable and still reports success, so the script fails if any test was skipped. GitHub Actions runs the same script.

[Load test results](docs/LOAD_TEST.md) show that password checks, not payment work, currently limit throughput.

See [the architecture](docs/ARCHITECTURE.md), [the local demo](docs/DEMO.md), and [the decision log](docs/DECISIONS.md).

