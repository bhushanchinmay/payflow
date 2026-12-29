# Local demo

## Requirements

- Docker Desktop and Docker Compose.
- Java 21 and Maven for the test suite.
- `curl` and Python 3 for the scenario runner.
- Available ports: `8080`, `8081`, `15432`, and `29092`.

## Start

From the project root:

```bash
COMPOSE_PROJECT_NAME=payflow-live docker compose up --build -d
COMPOSE_PROJECT_NAME=payflow-live docker compose ps
```

Wait until PostgreSQL and Kafka are healthy. The operations page is at <http://localhost:8080/>. API documentation is at <http://localhost:8080/swagger-ui.html>.

The local accounts are `operator` / `operator-local` and `auditor` / `auditor-local`. The operator can write through the API. The auditor has read-only access. These are sample credentials for the local environment. Override them through the environment variables documented in the README.

## Run the scenarios

```bash
COMPOSE_PROJECT_NAME=payflow-live ./scripts/demo.sh
```

The runner uses local services and sample accounts. It performs payments, a repeated request, a reversal, concurrent spending, a simulated timeout, statement imports, a Kafka restart, and a settlement close. Its final request compares stored balances with ledger-derived balances.

The database persists across runs. Payment keys are unique for each run, but account balances and closed settlement windows remain in the database. The scenario runner assumes the initial sample balances. Repeating it against an already-used database can change the results.

## Inspect the results

The operations page has four views:

- Payments and lifecycle history.
- Accounts, reserved funds, available balances, and ledger entries.
- Settlement windows and participant positions.
- Reconciliation runs and open differences.

The page loads the selected tab. Use **Show timeline** beside a payment to see its history. The ledger shows 50 entries at a time, newest first, and you can filter it by account. **Refresh data** reloads the selected tab and starts the ledger at the first page.

Metrics are at <http://localhost:8080/actuator/prometheus>. Health is at <http://localhost:8080/actuator/health>.

To configure the simulated result for the next payment request:

```bash
curl --fail --silent -X POST http://localhost:8081/demo/next-result/TIMEOUT
```

Supported values are `SUCCESS`, `REJECTED`, and `TIMEOUT`.

## Tests

With Docker running:

```bash
./scripts/verify.sh
```

The script finds Colima on a Mac if Docker Desktop is not used. To run `mvn` directly with Colima, first set:

```bash
export DOCKER_HOST=unix://$HOME/.colima/default/docker.sock
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
```

The suite contains Java checks for money, journals, request conflicts, rail result persistence, and retry behavior. PostgreSQL tests cover payment processing, settlement, recurring reconciliation differences, immutable history, and HTTP role permissions. These tests disable Kafka listeners and the scheduled publisher. The scenario runner checks the full broker flow separately. Without Docker, the PostgreSQL tests are skipped and the script fails.

## Stop

```bash
COMPOSE_PROJECT_NAME=payflow-live docker compose down
```

This keeps the database volume.

## Reset sample data

The following removes this Compose project's database and rail-result volumes, including all local demo records:

```bash
COMPOSE_PROJECT_NAME=payflow-live docker compose down -v
COMPOSE_PROJECT_NAME=payflow-live docker compose up --build -d
```

PayFlow uses a simulated payment rail and sample accounts. It does not transfer real money. Version 1 accepts INR only and retains the original fee on reversal.

## Daily close and persistent results

Settlement positions come from payment and reversal entries posted on the UTC business date. A window cannot close while any payment remains `SENT` or `UNKNOWN`. A closed date rejects new financial postings. Exact repeats of existing requests still return the stored result.

The simulator writes one result file per payment ID before publishing its response. The named `payflow-rail` volume preserves those results when the container restarts. This local design runs one simulator writer. It does not support multiple writers sharing the same result directory.

CSV statements use the five-column header shown by the scenario runner. IDs must be nonblank and at most 100 characters. Amounts are positive with at most 17 integer digits and two decimal places. Currency is a three-letter uppercase code. Supported external statuses are `SUCCESS`, `COMMITTED`, and `REJECTED`. All rows use the same settlement date.
