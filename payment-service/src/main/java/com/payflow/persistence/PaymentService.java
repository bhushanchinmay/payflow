package com.payflow.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.payflow.kernel.*;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

@Service
public class PaymentService {
    public static final UUID FEE_REVENUE_ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000999");
    private final AccountRepository accounts;
    private final PaymentRepository payments;
    private final PaymentTimelineRepository timelines;
    private final JournalTransactionRepository journals;
    private final LedgerEntryRepository entries;
    private final ReversalRepository reversals;
    private final AuditRecordRepository audits;
    private final OutboxEventRepository outbox;
    private final ProcessedEventRepository processedEvents;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final SettlementGuard settlementGuard;
    private final TransactionTemplate transactions;

    public PaymentService(AccountRepository accounts, PaymentRepository payments, PaymentTimelineRepository timelines,
                          JournalTransactionRepository journals, LedgerEntryRepository entries, ReversalRepository reversals,
                          AuditRecordRepository audits, OutboxEventRepository outbox, ProcessedEventRepository processedEvents,
                          ObjectMapper json, MeterRegistry metrics, SettlementGuard settlementGuard,
                          PlatformTransactionManager transactionManager) {
        this.accounts = accounts; this.payments = payments; this.timelines = timelines; this.journals = journals;
        this.entries = entries; this.reversals = reversals; this.audits = audits; this.outbox = outbox;
        this.processedEvents = processedEvents; this.json = json; this.metrics = metrics; this.settlementGuard = settlementGuard;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public PaymentView create(String idempotencyKey, UUID sourceId, UUID destinationId, BigDecimal rawAmount, String currency, String operator) {
        requireIdempotencyKey(idempotencyKey);
        Optional<PaymentEntity> existing = payments.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            validateDuplicate(existing.get(), sourceId, destinationId, rawAmount, currency);
            return view(existing.get());
        }
        try {
            return transactions.execute(status -> createInTransaction(idempotencyKey, sourceId, destinationId, rawAmount, currency, operator));
        } catch (DataIntegrityViolationException race) {
            return payments.findByIdempotencyKey(idempotencyKey)
                    .map(payment -> {
                        validateDuplicate(payment, sourceId, destinationId, rawAmount, currency);
                        return view(payment);
                    }).orElseThrow(() -> race);
        }
    }

    private void validateDuplicate(PaymentEntity payment, UUID sourceId, UUID destinationId,
                                   BigDecimal amount, String currency) {
        if (!Objects.equals(payment.sourceAccountId, sourceId)
                || !Objects.equals(payment.destinationAccountId, destinationId)
                || amount == null || payment.amount.compareTo(amount) != 0
                || !Objects.equals(payment.currency, currency)) {
            throw new IllegalArgumentException("Idempotency-Key was already used for a different payment");
        }
    }

    private PaymentView createInTransaction(String idempotencyKey, UUID sourceId, UUID destinationId, BigDecimal rawAmount, String currency, String operator) {
        Instant now = DatabaseTime.now();
        settlementGuard.requireOpen(now.atZone(ZoneOffset.UTC).toLocalDate());
        if (sourceId.equals(destinationId)) throw new IllegalArgumentException("Source and destination accounts must differ");
        Money amount = new Money(rawAmount, Currency.getInstance(currency));
        if (amount.amount().signum() <= 0) throw new IllegalArgumentException("Amount must be positive");
        Money fee = FeePolicy.calculate(amount);
        Map<UUID, AccountEntity> locked = lockAccounts(sourceId, destinationId);
        AccountEntity source = locked.get(sourceId);
        AccountEntity destination = locked.get(destinationId);
        if (!source.currency.equals(currency) || !destination.currency.equals(currency)) throw new IllegalArgumentException("Account currencies must match payment currency");

        PaymentEntity payment = new PaymentEntity(UUID.randomUUID(), idempotencyKey, sourceId, destinationId,
                amount.amount(), fee.amount(), currency, FeePolicy.VERSION, now);
        payment = payments.save(payment);
        timelines.save(new PaymentTimelineEntity(payment.id, payment.status, null, now));
        BigDecimal total = amount.amount().add(fee.amount());
        if (source.availableBalance().compareTo(total) < 0) {
            transition(payment, PaymentStatus.REJECTED, "INSUFFICIENT_FUNDS", now);
            audit("PAYMENT_REJECTED", "PAYMENT", payment.id.toString(), operator, "Insufficient funds", now);
            metrics.counter("payflow.payments", "outcome", "rejected").increment();
            return view(payment);
        }

        source.reserve(total);
        transition(payment, PaymentStatus.RESERVED, null, now);
        transition(payment, PaymentStatus.SENT, null, now);
        addOutbox(payment.id, "payment.requested.v1", "payflow.payment.requested", idempotencyKey,
                Map.of("paymentId", payment.id, "externalPaymentId", payment.externalPaymentId,
                        "amount", payment.amount.toPlainString(), "currency", payment.currency), now);
        audit("PAYMENT_CREATED", "PAYMENT", payment.id.toString(), operator, "Funds reserved and request queued", now);
        return view(payment);
    }

    @Transactional
    public void applyRailResult(UUID eventId, UUID paymentId, String result, String correlationId) {
        if (processedEvents.existsById(eventId)) return;
        PaymentEntity payment = payments.findById(paymentId).orElseThrow(() -> new NoSuchElementException("Payment not found: " + paymentId));
        if (payment.status != PaymentStatus.SENT && payment.status != PaymentStatus.UNKNOWN) {
            processedEvents.save(new ProcessedEventEntity(eventId, DatabaseTime.now()));
            return;
        }
        Instant now = DatabaseTime.now();
        switch (result) {
            case "SUCCESS" -> commit(payment, now, "rail");
            case "REJECTED" -> reject(payment, now, "RAIL_REJECTED", "rail");
            case "TIMEOUT" -> {
                if (payment.status == PaymentStatus.SENT) transition(payment, PaymentStatus.UNKNOWN, "RAIL_TIMEOUT", now);
                metrics.counter("payflow.payments", "outcome", "unknown").increment();
                audit("PAYMENT_UNKNOWN", "PAYMENT", payment.id.toString(), "rail", "Reservation retained after timeout", now);
                addOutcomeEvent(payment, "payment.unknown.v1", now, correlationId);
            }
            default -> throw new IllegalArgumentException("Unsupported rail result: " + result);
        }
        processedEvents.save(new ProcessedEventEntity(eventId, now));
    }

    @Transactional
    public PaymentView confirmUnknown(UUID paymentId, String externalStatus, String operator) {
        PaymentEntity payment = payments.findById(paymentId).orElseThrow(() -> new NoSuchElementException("Payment not found: " + paymentId));
        if (payment.status != PaymentStatus.UNKNOWN) return view(payment);
        Instant now = DatabaseTime.now();
        if ("COMMITTED".equals(externalStatus) || "SUCCESS".equals(externalStatus)) commit(payment, now, operator);
        else if ("REJECTED".equals(externalStatus)) reject(payment, now, "RECONCILIATION_CONFIRMED_REJECTION", operator);
        else throw new IllegalArgumentException("External status cannot resolve UNKNOWN: " + externalStatus);
        return view(payment);
    }

    private void commit(PaymentEntity payment, Instant now, String operator) {
        settlementGuard.requireOpen(now.atZone(ZoneOffset.UTC).toLocalDate());
        Map<UUID, AccountEntity> locked = lockAccounts(payment.sourceAccountId, payment.destinationAccountId, FEE_REVENUE_ACCOUNT);
        BigDecimal total = payment.amount.add(payment.fee);
        locked.get(payment.sourceAccountId).debitReserved(total);
        locked.get(payment.destinationAccountId).credit(payment.amount);
        locked.get(FEE_REVENUE_ACCOUNT).credit(payment.fee);
        persistJournal(payment, "PAYMENT", LedgerPostings.payment(payment.sourceAccountId, payment.destinationAccountId,
                FEE_REVENUE_ACCOUNT, Money.inr(payment.amount.toPlainString()), Money.inr(payment.fee.toPlainString())), now);
        transition(payment, PaymentStatus.COMMITTED, null, now);
        audit("PAYMENT_COMMITTED", "PAYMENT", payment.id.toString(), operator, "Balanced journal posted", now);
        metrics.counter("payflow.payments", "outcome", "committed").increment();
        addOutcomeEvent(payment, "payment.committed.v1", now, payment.idempotencyKey);
    }

    private void reject(PaymentEntity payment, Instant now, String reason, String operator) {
        Map<UUID, AccountEntity> locked = lockAccounts(payment.sourceAccountId);
        locked.get(payment.sourceAccountId).release(payment.amount.add(payment.fee));
        transition(payment, PaymentStatus.REJECTED, reason, now);
        audit("PAYMENT_REJECTED", "PAYMENT", payment.id.toString(), operator, reason, now);
        metrics.counter("payflow.payments", "outcome", "rejected").increment();
        addOutcomeEvent(payment, "payment.rejected.v1", now, payment.idempotencyKey);
    }

    public PaymentView reverse(UUID paymentId, String idempotencyKey, String operator) {
        requireIdempotencyKey(idempotencyKey);
        Optional<ReversalEntity> duplicate = reversals.findByIdempotencyKey(idempotencyKey);
        if (duplicate.isPresent()) {
            if (!duplicate.get().paymentId.equals(paymentId)) {
                throw new IllegalArgumentException("Idempotency-Key was already used for a different reversal");
            }
            return get(paymentId);
        }
        return Objects.requireNonNull(transactions.execute(status -> reverseInTransaction(paymentId, idempotencyKey, operator)));
    }

    private PaymentView reverseInTransaction(UUID paymentId, String idempotencyKey, String operator) {
        PaymentEntity payment = payments.findById(paymentId).orElseThrow(() -> new NoSuchElementException("Payment not found: " + paymentId));
        if (payment.status == PaymentStatus.REVERSED) return view(payment);
        if (payment.status != PaymentStatus.COMMITTED) throw new IllegalStateException("Only a committed payment can be reversed");
        Instant now = DatabaseTime.now();
        settlementGuard.requireOpen(now.atZone(ZoneOffset.UTC).toLocalDate());
        Map<UUID, AccountEntity> locked = lockAccounts(payment.sourceAccountId, payment.destinationAccountId);
        AccountEntity receiver = locked.get(payment.destinationAccountId);
        if (receiver.availableBalance().compareTo(payment.amount) < 0) throw new IllegalStateException("Receiver has insufficient funds for reversal");
        receiver.debit(payment.amount);
        locked.get(payment.sourceAccountId).credit(payment.amount);
        UUID journalId = persistJournal(payment, "REVERSAL", LedgerPostings.reversal(payment.sourceAccountId,
                payment.destinationAccountId, Money.inr(payment.amount.toPlainString())), now);
        reversals.save(new ReversalEntity(UUID.randomUUID(), payment.id, idempotencyKey, journalId, now));
        transition(payment, PaymentStatus.REVERSED, "FEE_NOT_REFUNDED", now);
        audit("PAYMENT_REVERSED", "PAYMENT", payment.id.toString(), operator, "Original fee retained", now);
        addOutcomeEvent(payment, "payment.reversed.v1", now, idempotencyKey);
        return view(payment);
    }

    public PaymentView get(UUID id) {
        return payments.findById(id).map(this::view).orElseThrow(() -> new NoSuchElementException("Payment not found: " + id));
    }

    public List<PaymentView> list() { return payments.findAllByOrderByCreatedAtDesc().stream().map(this::view).toList(); }

    public List<TimelineView> timeline(UUID paymentId) {
        get(paymentId);
        return timelines.findByPaymentIdOrderByOccurredAtAscIdAsc(paymentId).stream()
                .map(t -> new TimelineView(t.status, t.reason, t.occurredAt)).toList();
    }

    public List<LedgerView> ledger(UUID paymentId) {
        get(paymentId);
        List<UUID> ids = journals.findByPaymentIdOrderByCreatedAt(paymentId).stream().map(j -> j.id).toList();
        if (ids.isEmpty()) return List.of();
        return entries.findByJournalIds(ids).stream().map(this::ledgerView).toList();
    }

    private Map<UUID, AccountEntity> lockAccounts(UUID... ids) {
        List<UUID> sorted = Arrays.stream(ids).distinct().sorted().toList();
        List<AccountEntity> found = accounts.findLockedByIds(sorted);
        if (found.size() != sorted.size()) throw new NoSuchElementException("One or more accounts do not exist");
        Map<UUID, AccountEntity> result = new HashMap<>();
        found.forEach(a -> result.put(a.id, a));
        return result;
    }

    private void transition(PaymentEntity payment, PaymentStatus target, String reason, Instant now) {
        payment.transition(target, now);
        timelines.save(new PaymentTimelineEntity(payment.id, target, reason, now));
    }

    private UUID persistJournal(PaymentEntity payment, String type, JournalTransaction transaction, Instant now) {
        UUID journalId = UUID.randomUUID();
        journals.save(new JournalTransactionEntity(journalId, payment.id, type, now));
        transaction.entries().forEach(entry -> entries.save(new LedgerEntryEntity(UUID.randomUUID(), journalId,
                entry.accountId(), entry.direction(), entry.money().amount(), entry.money().currency().getCurrencyCode(), now)));
        return journalId;
    }

    private void addOutcomeEvent(PaymentEntity payment, String type, Instant now, String correlationId) {
        addOutbox(payment.id, type, "payflow.payment.events", correlationId,
                Map.of("paymentId", payment.id, "status", payment.status.name()), now);
    }

    private void addOutbox(UUID aggregateId, String type, String topic, String correlationId, Map<String, ?> payload, Instant now) {
        try {
            outbox.save(new OutboxEventEntity(UUID.randomUUID(), type, aggregateId, now, correlationId, json.writeValueAsString(payload), topic));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not create event", e);
        }
    }

    private void audit(String action, String type, String id, String operator, String details, Instant now) {
        audits.save(new AuditRecordEntity(action, type, id, operator == null ? "system" : operator, details, now));
    }

    private void requireIdempotencyKey(String key) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Idempotency-Key is required");
        if (key.length() > 200) throw new IllegalArgumentException("Idempotency-Key cannot exceed 200 characters");
    }

    private PaymentView view(PaymentEntity p) {
        return new PaymentView(p.id, p.status, p.sourceAccountId, p.destinationAccountId, p.amount, p.fee,
                p.currency, p.feePolicyVersion, p.externalPaymentId, p.createdAt, p.updatedAt);
    }

    private LedgerView ledgerView(LedgerEntryEntity e) {
        return new LedgerView(e.id, e.journalId, e.accountId, e.direction, e.amount, e.currency, e.createdAt);
    }

    public record PaymentView(UUID id, PaymentStatus status, UUID sourceAccountId, UUID destinationAccountId,
                              BigDecimal amount, BigDecimal fee, String currency, String feePolicyVersion,
                              String externalPaymentId, Instant createdAt, Instant updatedAt) {}
    public record TimelineView(PaymentStatus status, String reason, Instant occurredAt) {}
    public record LedgerView(UUID id, UUID journalId, UUID accountId, EntryDirection direction,
                             BigDecimal amount, String currency, Instant createdAt) {}
}
