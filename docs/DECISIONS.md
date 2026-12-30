# Decision log

Each decision records the chosen option, what was rejected, the current cost, and when to reconsider it.

## 1. Modular monolith plus simulator

Chosen: keep payment, ledger, settlement, and reconciliation in one application. Keep only the external rail simulator separate.

Rejected: many small services. They add network calls, deployment work, and distributed failure paths before the domain needs them.

Cost: modules cannot scale or deploy separately. Revisit when measured load or separate team ownership requires it.

## 2. PostgreSQL is the source of truth

Chosen: store current business state and immutable financial history in PostgreSQL.

Rejected: event sourcing, where events alone rebuild all state.

Cost: state changes need careful transactions. Revisit only if full event replay becomes a proven business requirement.

## 3. Immutable entries plus balance projection

Chosen: journal entries are permanent history, while account balances are stored for fast reads. A check recalculates balances from entries.

Rejected: calculating every balance on each request.

Cost: two representations must remain consistent. The transaction boundary and reconciliation check control that risk.

## 4. Pessimistic account locks and optimistic workflow versions

Chosen: lock account rows before money changes. Use a version number to detect competing payment and break updates.

Rejected: optimistic balance updates for spending and broad database locks.

Cost: one busy account can make requests wait. Revisit with measured lock wait data.

## 5. At-least-once events plus idempotency

Chosen: accept that Kafka can redeliver. Store every processed event ID so the same event has one financial effect.

Rejected: an end-to-end exactly-once claim.

Cost: processed event IDs need storage and retention. Add retention only after the longest replay period is known.

## 6. Transactional outbox

Chosen: save the business change and outgoing event in one database transaction, then publish later.

Rejected: writing to PostgreSQL and Kafka directly in one request.

Cost: events arrive after a short delay and need a worker. Revisit only if the chosen database and broker support a simpler proven atomic method.

Concurrent publishers use `SKIP LOCKED` rather than a claim lease. This needs no new columns or expiry rules, but a transaction and its row locks stay open while a batch is sent. Separate publishers may also send events out of order. Move to short claim transactions with a lease if slow Kafka sends hold connections for too long.

## 7. Keep uncertain money reserved

Chosen: a timeout moves the payment to `UNKNOWN`. Reserved money stays unavailable until reconciliation confirms success or rejection.

Rejected: releasing funds automatically after a timeout.

Cost: customers may wait for resolution. This is safer than allowing the same funds to be spent twice.

## 8. INR before multiple currencies

Chosen: version 1 accepts INR only, but every money value and database row keeps a currency field.

Rejected: currency conversion and foreign exchange rules.

Cost: no cross-currency payments. Revisit when a real use case defines rates, rounding, and accounting rules.

## 9. Local Docker before cloud deployment

Chosen: one Docker Compose file starts PostgreSQL, Kafka, the service, and the simulator.

Rejected: AWS and Kubernetes files.

Cost: it is a demonstration environment, not a multi-zone production design. Add cloud deployment only for a specific target or deployment need.

## 10. Excluded infrastructure

Redis, Elasticsearch, a rules engine, schema registry, external identity provider, and custom JWT code are excluded.

PostgreSQL handles current query and consistency needs. Versioned JSON events are small and controlled by this repository. HTTP Basic with environment credentials is enough for a local demo.

Revisit an excluded tool only when a measured limit or concrete integration requires it.

## 11. Simple deterministic CSV

Chosen: parse the exact five-column statement format with the Java standard library.

Rejected: a CSV library for quoted fields and embedded commas.

Cost: fields cannot contain commas or multiline text. The defined statement contains IDs, numbers, codes, statuses, and dates, so this limit is safe. Add a full CSV parser if the external format grows free-text fields.


## 12. Daily settlement close

Chosen: calculate participant positions from posted payment and reversal entries by UTC date. Shared database advisory locks admit money changes, while an exclusive lock closes the date. Close waits for active writers and rejects unresolved payments. Closed dates reject new postings, while exact repeated requests remain readable.

Cost: this demo blocks close while any payment is unresolved. Per-participant cutoffs and late-adjustment batches require separate business rules before they are added.

## 13. Persisted simulated outcomes

Chosen: store one outcome file per payment before publishing its result. A temporary file and atomic rename keep incomplete files from becoming visible. The named Docker volume preserves outcomes across restarts. A storage failure retains the configured outcome for retry.

Cost: one simulator instance writes the directory. Multiple writers would need a shared persistent store with a uniqueness rule.

## 14. Recurring reconciliation differences

Chosen: link a difference to every run in which it occurs. A resolved difference can reopen, with earlier resolution records and previous details retained in audit history.

Cost: a single break record represents repeated occurrences, rather than making a separate case for every file. Run links and audit records retain the occurrence history.
