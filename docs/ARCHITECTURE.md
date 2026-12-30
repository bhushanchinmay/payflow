# Architecture

## System view

```mermaid
flowchart LR
    User[Operator or auditor] --> API[Payment service API and operations page]
    API --> DB[(PostgreSQL 16)]
    API --> Outbox[Outbox publisher]
    Outbox --> Kafka[(Kafka KRaft)]
    Kafka --> Rail[Rail simulator]
    Rail --> Kafka
    Kafka --> Consumer[Idempotent result consumer]
    Consumer --> DB
    API --> Metrics[Actuator and Prometheus metrics]
```

The payment service is a modular monolith. PostgreSQL holds account projections, payments, immutable journals, audit history, outbox events, settlement data, and reconciliation data. The rail simulator is separate because an external rail has an independent failure boundary.

## Payment sequence

```mermaid
sequenceDiagram
    actor Operator
    participant API as Payment API
    participant DB as PostgreSQL
    participant O as Outbox worker
    participant K as Kafka
    participant R as Rail simulator
    Operator->>API: POST payment + Idempotency-Key
    API->>DB: Lock accounts in sorted order
    API->>DB: Reserve amount + fee, save SENT payment and outbox event
    API-->>Operator: 202 Accepted
    O->>DB: Read pending event
    O->>K: payment.requested.v1
    R->>K: rail.payment.result.v1
    K->>API: Result, at least once
    API->>DB: Check processed event ID
    alt SUCCESS
        API->>DB: Post balanced journal and update balances
        API->>DB: Move payment to COMMITTED
    else REJECTED
        API->>DB: Release reservation and move to REJECTED
    else TIMEOUT
        API->>DB: Keep reservation and move to UNKNOWN
    end
```

## Consistency boundaries

Creating a payment, reserving funds, writing its timeline, audit record, and outgoing event are one PostgreSQL transaction. Consuming a rail result, changing balances, writing the journal, timeline, audit record, processed event ID, and outgoing event are also one PostgreSQL transaction.

Publishing to Kafka is deliberately separate. If the process or broker fails, the outbox row remains pending and is tried again. This gives at-least-once delivery without claiming end-to-end exactly-once processing.

After five failed attempts, an event goes to `<topic>.parking-lot` and leaves the outbox queue, so one bad event cannot retry forever. A payment whose request is parked stays `SENT` with its funds reserved. An operator can queue the event again with `POST /api/v1/outbox/{id}/replay`, and the replay is written to the audit log.

Several publishers can run at once. Each locks the rows it is sending with `FOR UPDATE SKIP LOCKED`, so the others skip those rows. A crash after Kafka accepts an event but before the commit can still send it again.

