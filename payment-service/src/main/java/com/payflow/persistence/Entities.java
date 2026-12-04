package com.payflow.persistence;

import com.payflow.kernel.EntryDirection;
import com.payflow.kernel.PaymentStatus;
import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "accounts")
class AccountEntity {
    @Id UUID id;
    @Column(name = "participant_id", nullable = false) UUID participantId;
    @Column(nullable = false) String name;
    @Column(nullable = false, length = 3) String currency;
    @Column(nullable = false, precision = 19, scale = 2) BigDecimal balance;
    @Column(name = "reserved_balance", nullable = false, precision = 19, scale = 2) BigDecimal reservedBalance;
    @Version long version;
    protected AccountEntity() {}

    BigDecimal availableBalance() { return balance.subtract(reservedBalance); }
    void reserve(BigDecimal amount) { reservedBalance = reservedBalance.add(amount); }
    void release(BigDecimal amount) { reservedBalance = reservedBalance.subtract(amount); }
    void debitReserved(BigDecimal amount) { balance = balance.subtract(amount); release(amount); }
    void debit(BigDecimal amount) { balance = balance.subtract(amount); }
    void credit(BigDecimal amount) { balance = balance.add(amount); }
}

@Entity
@Table(name = "payments")
class PaymentEntity {
    @Id UUID id;
    @Column(name = "idempotency_key", nullable = false, unique = true) String idempotencyKey;
    @Column(name = "source_account_id", nullable = false) UUID sourceAccountId;
    @Column(name = "destination_account_id", nullable = false) UUID destinationAccountId;
    @Column(nullable = false, precision = 19, scale = 2) BigDecimal amount;
    @Column(nullable = false, precision = 19, scale = 2) BigDecimal fee;
    @Column(nullable = false, length = 3) String currency;
    @Column(name = "fee_policy_version", nullable = false) String feePolicyVersion;
    @Enumerated(EnumType.STRING) @Column(nullable = false) PaymentStatus status;
    @Column(name = "external_payment_id", nullable = false, unique = true) String externalPaymentId;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    @Column(name = "updated_at", nullable = false) Instant updatedAt;
    @Version long version;
    protected PaymentEntity() {}

    PaymentEntity(UUID id, String idempotencyKey, UUID sourceAccountId, UUID destinationAccountId,
                  BigDecimal amount, BigDecimal fee, String currency, String feePolicyVersion, Instant now) {
        this.id = id; this.idempotencyKey = idempotencyKey; this.sourceAccountId = sourceAccountId;
        this.destinationAccountId = destinationAccountId; this.amount = amount; this.fee = fee;
        this.currency = currency; this.feePolicyVersion = feePolicyVersion; this.status = PaymentStatus.RECEIVED;
        this.externalPaymentId = id.toString(); this.createdAt = now; this.updatedAt = now;
    }

    void transition(PaymentStatus target, Instant now) {
        status.requireTransitionTo(target);
        status = target;
        updatedAt = now;
    }
}

@Entity
@Table(name = "payment_timeline")
class PaymentTimelineEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(name = "payment_id", nullable = false) UUID paymentId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) PaymentStatus status;
    String reason;
    @Column(name = "occurred_at", nullable = false) Instant occurredAt;
    protected PaymentTimelineEntity() {}
    PaymentTimelineEntity(UUID paymentId, PaymentStatus status, String reason, Instant occurredAt) {
        this.paymentId = paymentId; this.status = status; this.reason = reason; this.occurredAt = occurredAt;
    }
}

@Entity
@Table(name = "journal_transactions")
class JournalTransactionEntity {
    @Id UUID id;
    @Column(name = "payment_id") UUID paymentId;
    @Column(nullable = false) String type;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    protected JournalTransactionEntity() {}
    JournalTransactionEntity(UUID id, UUID paymentId, String type, Instant createdAt) {
        this.id = id; this.paymentId = paymentId; this.type = type; this.createdAt = createdAt;
    }
}

@Entity
@Table(name = "ledger_entries")
class LedgerEntryEntity {
    @Id UUID id;
    @Column(name = "journal_id", nullable = false) UUID journalId;
    @Column(name = "account_id", nullable = false) UUID accountId;
    @Enumerated(EnumType.STRING) @Column(nullable = false) EntryDirection direction;
    @Column(nullable = false, precision = 19, scale = 2) BigDecimal amount;
    @Column(nullable = false, length = 3) String currency;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    protected LedgerEntryEntity() {}
    LedgerEntryEntity(UUID id, UUID journalId, UUID accountId, EntryDirection direction, BigDecimal amount, String currency, Instant createdAt) {
        this.id = id; this.journalId = journalId; this.accountId = accountId; this.direction = direction;
        this.amount = amount; this.currency = currency; this.createdAt = createdAt;
    }
}

@Entity
@Table(name = "reversals")
class ReversalEntity {
    @Id UUID id;
    @Column(name = "payment_id", nullable = false, unique = true) UUID paymentId;
    @Column(name = "idempotency_key", nullable = false, unique = true) String idempotencyKey;
    @Column(name = "journal_id", nullable = false) UUID journalId;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    protected ReversalEntity() {}
    ReversalEntity(UUID id, UUID paymentId, String idempotencyKey, UUID journalId, Instant createdAt) {
        this.id = id; this.paymentId = paymentId; this.idempotencyKey = idempotencyKey; this.journalId = journalId; this.createdAt = createdAt;
    }
}

@Entity
@Table(name = "audit_records")
class AuditRecordEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(nullable = false) String action;
    @Column(name = "aggregate_type", nullable = false) String aggregateType;
    @Column(name = "aggregate_id", nullable = false) String aggregateId;
    @Column(name = "operator_name", nullable = false) String operatorName;
    @Column(columnDefinition = "text") String details;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    protected AuditRecordEntity() {}
    AuditRecordEntity(String action, String aggregateType, String aggregateId, String operatorName, String details, Instant createdAt) {
        this.action = action; this.aggregateType = aggregateType; this.aggregateId = aggregateId;
        this.operatorName = operatorName; this.details = details; this.createdAt = createdAt;
    }
}

@Entity
@Table(name = "outbox_events")
class OutboxEventEntity {
    @Id UUID id;
    @Column(name = "event_type", nullable = false) String eventType;
    @Column(name = "event_version", nullable = false) int eventVersion;
    @Column(name = "aggregate_id", nullable = false) UUID aggregateId;
    @Column(name = "occurred_at", nullable = false) Instant occurredAt;
    @Column(name = "correlation_id", nullable = false) String correlationId;
    @Column(nullable = false, columnDefinition = "text") String payload;
    @Column(nullable = false) String topic;
    @Column(name = "published_at") Instant publishedAt;
    @Column(nullable = false) int attempts;
    @Column(name = "last_error") String lastError;
    protected OutboxEventEntity() {}
    OutboxEventEntity(UUID id, String eventType, UUID aggregateId, Instant occurredAt, String correlationId, String payload, String topic) {
        this.id = id; this.eventType = eventType; this.eventVersion = 1; this.aggregateId = aggregateId;
        this.occurredAt = occurredAt; this.correlationId = correlationId; this.payload = payload; this.topic = topic;
    }
    void published(Instant now) { publishedAt = now; lastError = null; }
    void failed(Exception error) { attempts++; lastError = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage().substring(0, Math.min(1000, error.getMessage().length())); }
    void replay() { publishedAt = null; attempts = 0; lastError = null; }
}

@Entity
@Table(name = "processed_events")
class ProcessedEventEntity {
    @Id @Column(name = "event_id") UUID eventId;
    @Column(name = "processed_at", nullable = false) Instant processedAt;
    protected ProcessedEventEntity() {}
    ProcessedEventEntity(UUID eventId, Instant processedAt) { this.eventId = eventId; this.processedAt = processedAt; }
}

@Entity
@Table(name = "settlement_windows")
class SettlementWindowEntity {
    @Id UUID id;
    @Column(name = "business_date", nullable = false) LocalDate businessDate;
    @Column(nullable = false) String currency;
    @Column(nullable = false) String status;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    @Column(name = "closed_at") Instant closedAt;
    protected SettlementWindowEntity() {}
    SettlementWindowEntity(UUID id, LocalDate businessDate, String currency, Instant now) {
        this.id = id; this.businessDate = businessDate; this.currency = currency; this.status = "OPEN"; this.createdAt = now;
    }
    void close(Instant now) { if (!"OPEN".equals(status)) throw new IllegalStateException("Settlement window is already closed"); status = "CLOSED"; closedAt = now; }
}

@Entity
@Table(name = "settlement_positions")
class SettlementPositionEntity {
    @Id UUID id;
    @Column(name = "window_id", nullable = false) UUID windowId;
    @Column(name = "participant_code", nullable = false) String participantCode;
    @Column(name = "net_amount", nullable = false, precision = 19, scale = 2) BigDecimal netAmount;
    @Column(nullable = false) String currency;
    protected SettlementPositionEntity() {}
    SettlementPositionEntity(UUID id, UUID windowId, String participantCode, BigDecimal netAmount, String currency) {
        this.id = id; this.windowId = windowId; this.participantCode = participantCode; this.netAmount = netAmount; this.currency = currency;
    }
}

@Entity
@Table(name = "reconciliation_runs")
class ReconciliationRunEntity {
    @Id UUID id;
    @Column(name = "input_hash", nullable = false, unique = true) String inputHash;
    @Column(name = "settlement_date", nullable = false) LocalDate settlementDate;
    @Column(name = "row_count", nullable = false) int rowCount;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    protected ReconciliationRunEntity() {}
    ReconciliationRunEntity(UUID id, String inputHash, LocalDate settlementDate, int rowCount, Instant now) {
        this.id = id; this.inputHash = inputHash; this.settlementDate = settlementDate; this.rowCount = rowCount; this.createdAt = now;
    }
}

@Entity
@Table(name = "reconciliation_breaks")
class ReconciliationBreakEntity {
    @Id UUID id;
    @Column(name = "run_id", nullable = false) UUID runId;
    @Column(name = "payment_id") UUID paymentId;
    @Column(name = "external_payment_id") String externalPaymentId;
    @Column(name = "break_type", nullable = false) String breakType;
    @Column(nullable = false) String details;
    @Column(nullable = false) String status;
    @Column(name = "dedupe_key", nullable = false, unique = true) String dedupeKey;
    @Version long version;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    protected ReconciliationBreakEntity() {}
    ReconciliationBreakEntity(UUID id, UUID runId, UUID paymentId, String externalPaymentId, String breakType, String details, String dedupeKey, Instant now) {
        this.id = id; this.runId = runId; this.paymentId = paymentId; this.externalPaymentId = externalPaymentId;
        this.breakType = breakType; this.details = details; this.dedupeKey = dedupeKey; this.status = "OPEN"; this.createdAt = now;
    }
    void resolve() { if (!"OPEN".equals(status)) throw new IllegalStateException("Break is already resolved"); status = "RESOLVED"; }
    void reopen(String details) { this.details = details; this.status = "OPEN"; }
}

@Embeddable
class ReconciliationRunBreakId {
    @Column(name = "run_id") UUID runId;
    @Column(name = "break_id") UUID breakId;
    protected ReconciliationRunBreakId() {}
    ReconciliationRunBreakId(UUID runId, UUID breakId) { this.runId = runId; this.breakId = breakId; }
    @Override public boolean equals(Object other) {
        return other instanceof ReconciliationRunBreakId id && Objects.equals(runId, id.runId) && Objects.equals(breakId, id.breakId);
    }
    @Override public int hashCode() { return Objects.hash(runId, breakId); }
}

@Entity
@Table(name = "reconciliation_run_breaks")
class ReconciliationRunBreakEntity {
    @EmbeddedId ReconciliationRunBreakId id;
    @Column(name = "run_id", insertable = false, updatable = false) UUID runId;
    @Column(name = "break_id", insertable = false, updatable = false) UUID breakId;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    protected ReconciliationRunBreakEntity() {}
    ReconciliationRunBreakEntity(UUID runId, UUID breakId, Instant createdAt) {
        this.id = new ReconciliationRunBreakId(runId, breakId); this.runId = runId; this.breakId = breakId; this.createdAt = createdAt;
    }
}

@Entity
@Table(name = "break_resolutions")
class BreakResolutionEntity {
    @Id UUID id;
    @Column(name = "break_id", nullable = false) UUID breakId;
    @Column(nullable = false) String resolution;
    @Column(nullable = false) String note;
    @Column(name = "operator_name", nullable = false) String operatorName;
    @Column(name = "created_at", nullable = false) Instant createdAt;
    protected BreakResolutionEntity() {}
    BreakResolutionEntity(UUID id, UUID breakId, String resolution, String note, String operatorName, Instant now) {
        this.id = id; this.breakId = breakId; this.resolution = resolution; this.note = note; this.operatorName = operatorName; this.createdAt = now;
    }
}
