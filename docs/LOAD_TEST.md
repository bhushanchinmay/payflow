# Load test

`tools/load-test/load_test.py` creates its own funded accounts, sends payments, waits for them to finish, counts repeated Kafka sends, and compares balances with the ledger. It exits with an error if a payment is lost or a balance is wrong. It needs only Python 3 and the running Compose stack.

```bash
COMPOSE_PROJECT_NAME=payflow-live python3 tools/load-test/load_test.py
```

It adds permanent test accounts and payments. Use a stack you can delete. Repeat `--url` to test several service copies, set `--pairs 1` to send every payment between the same two accounts, or use `--reads` to measure the cost of a login.

## Results, 29 December 2026

Measured by the [Load test workflow](https://github.com/bhushanchinmay/payflow/actions/runs/52579044916) on a shared GitHub machine with 4 CPUs and 15 GiB of memory. The client, database, Kafka, and services shared that machine. There were 16 clients. Each payment run lasted 15 seconds and ran twice.

| Payments | Accepted per second | p95 latency | Completed per second | Repeated sends | Balance differences |
|---|---:|---:|---:|---:|---:|
| 1 copy, 20 account pairs | 34 to 40 | 642 to 716 ms | 33 to 38 | 0 | 0 |
| 1 copy, 1 account pair | 37 to 40 | 612 to 631 ms | 32 to 36 | 0 | 0 |
| 2 copies, 20 account pairs | 37 to 42 | 652 to 686 ms | 35 to 39 | 0 | 0 |

"Completed" includes the time for Kafka, the rail simulator, and the final ledger entries.

Two other runs of the same workflow accepted 39 to 46 payments per second. Shared machines vary, so treat differences of this size as noise.

## What limits it

| Request | Per second | p95 latency |
|---|---:|---:|
| Health check without a login | 2297 | 14 ms |
| The same health check with a login | 48 | 521 ms |
| Account read with a login | 46 | 560 ms |

HTTP Basic sends the password with every request, and the service checks it with BCrypt each time. BCrypt is slow on purpose, to make stolen password hashes hard to guess. That check uses the CPUs before payment work becomes the limit.

Weakening BCrypt would be the wrong fix. A better one checks the password once and then accepts a short-lived token. That is a security design change, so it is not part of this work.

## What this does not show

- The limit of the payment, database, or Kafka code. Login cost hides it.
- The cost of account locks. One pair and twenty pairs look alike only because neither run got past the login limit.
- Any gain from a second copy. Both copies shared the same CPUs.
- Production capacity.

## Repeated sends before the fix

Two copies of the older publisher on real Kafka sent 131 repeats for 311 payments in one 12-second run on a laptop. The fixed version sent none in two runs on the same laptop. Balances matched in every run.
