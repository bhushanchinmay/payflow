package com.payflow.persistence;

import com.payflow.kernel.PaymentStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

@Service
public class SettlementService {
    @PersistenceContext
    private EntityManager entityManager;
    private final SettlementWindowRepository windows;
    private final SettlementPositionRepository positions;
    private final PaymentRepository payments;
    private final LedgerEntryRepository ledgerEntries;
    private final AuditRecordRepository audits;
    private final MeterRegistry metrics;
    private final SettlementGuard guard;

    public SettlementService(SettlementWindowRepository windows, SettlementPositionRepository positions,
                             PaymentRepository payments, LedgerEntryRepository ledgerEntries, AuditRecordRepository audits,
                             MeterRegistry metrics, SettlementGuard guard) {
        this.windows = windows; this.positions = positions; this.payments = payments; this.ledgerEntries = ledgerEntries;
        this.audits = audits; this.metrics = metrics; this.guard = guard;
    }

    @Transactional
    public WindowView create(LocalDate businessDate, String currency, String operator) {
        requireInr(currency);
        guard.lock(businessDate);
        Optional<SettlementWindowEntity> existing = windows.findByBusinessDateAndCurrency(businessDate, currency);
        SettlementWindowEntity window = existing.orElseGet(() -> windows.save(new SettlementWindowEntity(UUID.randomUUID(), businessDate, currency, DatabaseTime.now())));
        if (existing.isEmpty()) audits.save(new AuditRecordEntity("SETTLEMENT_WINDOW_CREATED", "SETTLEMENT_WINDOW", window.id.toString(), operator, businessDate.toString(), DatabaseTime.now()));
        return view(window);
    }

    @Transactional
    public WindowView close(UUID id, String operator) {
        SettlementWindowEntity window = windows.findById(id).orElseThrow(() -> new NoSuchElementException("Settlement window not found: " + id));
        guard.lock(window.businessDate);
        entityManager.refresh(window);
        if ("CLOSED".equals(window.status)) return view(window);
        if (window.businessDate.isAfter(LocalDate.now(ZoneOffset.UTC))) throw new IllegalArgumentException("Cannot close a future settlement date");
        if (payments.existsByStatusIn(List.of(PaymentStatus.SENT, PaymentStatus.UNKNOWN))) {
            throw new IllegalStateException("Cannot close while payments are SENT or UNKNOWN");
        }
        Instant start = window.businessDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = window.businessDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Map<String, BigDecimal> calculated = new TreeMap<>();
        for (Object[] row : ledgerEntries.netPositions(start, end)) calculated.put((String) row[0], ((BigDecimal) row[1]).setScale(2));
        calculated.forEach((participant, amount) -> positions.save(new SettlementPositionEntity(UUID.randomUUID(), window.id, participant, amount, window.currency)));
        window.close(DatabaseTime.now());
        audits.save(new AuditRecordEntity("SETTLEMENT_WINDOW_CLOSED", "SETTLEMENT_WINDOW", window.id.toString(), operator,
                "positions=" + calculated, DatabaseTime.now()));
        calculated.values().forEach(amount -> metrics.summary("payflow.settlement.position", "currency", window.currency).record(amount.abs().doubleValue()));
        return view(window);
    }

    public WindowView get(UUID id) {
        return windows.findById(id).map(this::view).orElseThrow(() -> new NoSuchElementException("Settlement window not found: " + id));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<WindowView> list() {
        List<SettlementWindowEntity> windowEntities = windows.findAllByOrderByBusinessDateDesc();
        if (windowEntities.isEmpty()) return List.of();

        Map<UUID, List<PositionView>> positionsByWindow = new HashMap<>();
        positions.findAllByOrderByWindowIdAscParticipantCodeAsc()
                .forEach(position -> positionsByWindow
                        .computeIfAbsent(position.windowId, ignored -> new ArrayList<>())
                        .add(new PositionView(position.participantCode, position.netAmount, position.currency)));

        return windowEntities.stream()
                .map(window -> new WindowView(window.id, window.businessDate, window.currency, window.status,
                        window.createdAt, window.closedAt, positionsByWindow.getOrDefault(window.id, List.of())))
                .toList();
    }

    private WindowView view(SettlementWindowEntity w) {
        List<PositionView> positionViews = positions.findByWindowIdOrderByParticipantCode(w.id).stream()
                .map(p -> new PositionView(p.participantCode, p.netAmount, p.currency)).toList();
        return new WindowView(w.id, w.businessDate, w.currency, w.status, w.createdAt, w.closedAt, positionViews);
    }

    private static void requireInr(String currency) { if (!"INR".equals(currency)) throw new IllegalArgumentException("Only INR is supported"); }

    public record PositionView(String participant, BigDecimal netAmount, String currency) {}
    public record WindowView(UUID id, LocalDate businessDate, String currency, String status, Instant createdAt,
                             Instant closedAt, List<PositionView> positions) {}
}
