package com.payflow.persistence;

import com.payflow.kernel.PaymentStatus;
import io.micrometer.core.instrument.Gauge;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ReconciliationService {
    private static final List<String> HEADER = List.of("external_payment_id", "amount", "currency", "external_status", "settlement_date");
    private final ReconciliationRunRepository runs;
    private final ReconciliationBreakRepository breaks;
    private final ReconciliationRunBreakRepository runBreaks;
    private final BreakResolutionRepository resolutions;
    private final PaymentRepository payments;
    private final PaymentService paymentService;
    private final AuditRecordRepository audits;

    public ReconciliationService(ReconciliationRunRepository runs, ReconciliationBreakRepository breaks,
                                 ReconciliationRunBreakRepository runBreaks,
                                 BreakResolutionRepository resolutions, PaymentRepository payments,
                                 PaymentService paymentService, AuditRecordRepository audits,
                                 io.micrometer.core.instrument.MeterRegistry metrics) {
        this.runs = runs; this.breaks = breaks; this.runBreaks = runBreaks; this.resolutions = resolutions; this.payments = payments;
        this.paymentService = paymentService; this.audits = audits;
        Gauge.builder("payflow.reconciliation.open.breaks", breaks, b -> b.countByStatus("OPEN")).register(metrics);
    }

    @Transactional
    public RunView importCsv(byte[] bytes, String operator) {
        String hash = sha256(bytes);
        Optional<ReconciliationRunEntity> duplicate = runs.findByInputHash(hash);
        if (duplicate.isPresent()) return view(duplicate.get());
        List<ExternalRow> rows = parse(bytes);
        if (rows.isEmpty()) throw new IllegalArgumentException("CSV must contain at least one data row");
        LocalDate settlementDate = rows.getFirst().settlementDate;
        if (rows.stream().anyMatch(row -> !settlementDate.equals(row.settlementDate))) {
            throw new IllegalArgumentException("All CSV rows must have the same settlement_date");
        }
        Instant now = DatabaseTime.now();
        ReconciliationRunEntity run = runs.save(new ReconciliationRunEntity(UUID.randomUUID(), hash, settlementDate, rows.size(), now));
        Set<String> externalIds = new HashSet<>();
        for (ExternalRow row : rows) {
            if (!externalIds.add(row.externalPaymentId)) throw new IllegalArgumentException("Duplicate external_payment_id: " + row.externalPaymentId);
            reconcileRow(run, row, operator);
        }

        Instant start = settlementDate.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = settlementDate.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        payments.findForDate(List.of(PaymentStatus.COMMITTED, PaymentStatus.UNKNOWN), start, end).stream()
                .filter(payment -> !externalIds.contains(payment.externalPaymentId))
                .forEach(payment -> addBreak(run, payment, payment.externalPaymentId, "MISSING_EXTERNAL_PAYMENT",
                        "Internal payment is absent from the external statement", operator));
        audits.save(new AuditRecordEntity("RECONCILIATION_IMPORTED", "RECONCILIATION_RUN", run.id.toString(), operator,
                "rows=" + rows.size(), now));
        return view(run);
    }

    private void reconcileRow(ReconciliationRunEntity run, ExternalRow row, String operator) {
        Optional<PaymentEntity> match = payments.findByExternalPaymentId(row.externalPaymentId);
        if (match.isEmpty()) {
            addBreak(run, null, row.externalPaymentId, "MISSING_INTERNAL_PAYMENT", "External payment has no internal record", operator);
            return;
        }
        PaymentEntity payment = match.get();
        boolean amountMatches = payment.amount.compareTo(row.amount) == 0;
        boolean currencyMatches = payment.currency.equals(row.currency);
        if (!amountMatches) addBreak(run, payment, row.externalPaymentId, "AMOUNT_MISMATCH", "internal=" + payment.amount + ", external=" + row.amount, operator);
        if (!currencyMatches) addBreak(run, payment, row.externalPaymentId, "CURRENCY_MISMATCH", "internal=" + payment.currency + ", external=" + row.currency, operator);
        if (payment.status == PaymentStatus.UNKNOWN && amountMatches && currencyMatches && Set.of("SUCCESS", "COMMITTED", "REJECTED").contains(row.externalStatus)) {
            paymentService.confirmUnknown(payment.id, row.externalStatus, operator);
            return;
        }
        String expected = payment.status == PaymentStatus.COMMITTED ? "COMMITTED" : payment.status.name();
        String external = "SUCCESS".equals(row.externalStatus) ? "COMMITTED" : row.externalStatus;
        if (!expected.equals(external)) addBreak(run, payment, row.externalPaymentId, "STATUS_MISMATCH", "internal=" + expected + ", external=" + external, operator);
    }

    private void addBreak(ReconciliationRunEntity run, PaymentEntity payment, String externalId, String type, String details, String operator) {
        String dedupe = run.settlementDate + "|" + externalId + "|" + type;
        Instant now = DatabaseTime.now();
        ReconciliationBreakEntity reconciliationBreak = breaks.findByDedupeKey(dedupe).orElseGet(() ->
                breaks.save(new ReconciliationBreakEntity(UUID.randomUUID(), run.id,
                        payment == null ? null : payment.id, externalId, type, details, dedupe, now)));
        if (!reconciliationBreak.runId.equals(run.id)) {
            if (!"OPEN".equals(reconciliationBreak.status)) {
                String previous = reconciliationBreak.details;
                reconciliationBreak.reopen(details);
                audits.save(new AuditRecordEntity("RECONCILIATION_BREAK_REOPENED", "RECONCILIATION_BREAK",
                        reconciliationBreak.id.toString(), operator, "previous=" + previous + ", new=" + details, now));
            } else if (!Objects.equals(reconciliationBreak.details, details)) {
                String previous = reconciliationBreak.details;
                reconciliationBreak.details = details;
                audits.save(new AuditRecordEntity("RECONCILIATION_BREAK_UPDATED", "RECONCILIATION_BREAK",
                        reconciliationBreak.id.toString(), operator, "previous=" + previous + ", new=" + details, now));
            }
            breaks.save(reconciliationBreak);
        }
        runBreaks.save(new ReconciliationRunBreakEntity(run.id, reconciliationBreak.id, now));
    }

    @Transactional
    public BreakView resolve(UUID id, String resolution, String note, long version, String operator) {
        if (resolution == null || resolution.isBlank() || note == null || note.isBlank()) throw new IllegalArgumentException("Resolution and note are required");
        ReconciliationBreakEntity reconciliationBreak = breaks.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Reconciliation break not found: " + id));
        if (reconciliationBreak.version != version) throw new IllegalStateException("Break was changed by another operator; reload and try again");
        reconciliationBreak.resolve();
        resolutions.save(new BreakResolutionEntity(UUID.randomUUID(), id, resolution, note, operator, DatabaseTime.now()));
        audits.save(new AuditRecordEntity("RECONCILIATION_BREAK_RESOLVED", "RECONCILIATION_BREAK", id.toString(), operator,
                resolution + ": " + note, DatabaseTime.now()));
        breaks.flush();
        return breakView(reconciliationBreak);
    }

    public RunView getRun(UUID id) { return runs.findById(id).map(this::view).orElseThrow(() -> new NoSuchElementException("Reconciliation run not found: " + id)); }
    public List<RunView> listRuns() {
        List<ReconciliationRunEntity> allRuns = runs.findAllByOrderByCreatedAtDesc();
        if (allRuns.isEmpty()) return List.of();
        Map<UUID, Long> breakCounts = runBreaks.countByRuns().stream()
                .collect(Collectors.toMap(ReconciliationRunBreakCount::getRunId, ReconciliationRunBreakCount::getBreakCount));
        return allRuns.stream().map(run -> view(run, breakCounts.getOrDefault(run.id, 0L))).toList();
    }

    @Transactional(readOnly = true)
    public List<BreakView> listBreaks() {
        Map<UUID, BreakWithHistory> grouped = new LinkedHashMap<>();
        for (Object[] row : breaks.findAllWithResolutionHistory()) {
            ReconciliationBreakEntity reconciliationBreak = (ReconciliationBreakEntity) row[0];
            BreakResolutionEntity resolution = (BreakResolutionEntity) row[1];
            BreakWithHistory item = grouped.computeIfAbsent(reconciliationBreak.id,
                    ignored -> new BreakWithHistory(reconciliationBreak, new ArrayList<>()));
            if (resolution != null) item.history().add(new ResolutionView(resolution.resolution, resolution.note,
                    resolution.operatorName, resolution.createdAt));
        }
        return grouped.values().stream().map(item -> breakView(item.entry(), List.copyOf(item.history()))).toList();
    }

    private RunView view(ReconciliationRunEntity run) {
        long breakCount = runBreaks.countByRunId(run.id);
        return view(run, breakCount);
    }

    private RunView view(ReconciliationRunEntity run, long breakCount) {
        return new RunView(run.id, run.settlementDate, run.rowCount, breakCount, run.createdAt);
    }

    private BreakView breakView(ReconciliationBreakEntity b) {
        List<ResolutionView> history = resolutions.findByBreakIdOrderByCreatedAt(b.id).stream()
                .map(r -> new ResolutionView(r.resolution, r.note, r.operatorName, r.createdAt)).toList();
        return breakView(b, history);
    }

    private BreakView breakView(ReconciliationBreakEntity b, List<ResolutionView> history) {
        return new BreakView(b.id, b.runId, b.paymentId, b.externalPaymentId, b.breakType, b.details,
                b.status, b.version, b.createdAt, history);
    }

    private record BreakWithHistory(ReconciliationBreakEntity entry, List<ResolutionView> history) {}

    private static List<ExternalRow> parse(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n").strip();
        String[] lines = text.split("\n");
        if (lines.length == 0 || !HEADER.equals(Arrays.stream(lines[0].split(",", -1)).map(String::trim).toList())) {
            throw new IllegalArgumentException("CSV header must be: " + String.join(",", HEADER));
        }
        List<ExternalRow> rows = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            String[] cells = Arrays.stream(lines[i].split(",", -1)).map(String::trim).toArray(String[]::new);
            if (cells.length != 5) throw new IllegalArgumentException("CSV row " + (i + 1) + " must have five columns");
            if (cells[0].isBlank() || cells[0].length() > 100) throw new IllegalArgumentException("Invalid external_payment_id on CSV row " + (i + 1));
            BigDecimal amount;
            try { amount = new BigDecimal(cells[1]); } catch (NumberFormatException error) { throw new IllegalArgumentException("Invalid amount on CSV row " + (i + 1)); }
            if (amount.scale() > 2 || amount.signum() <= 0 || amount.precision() - amount.scale() > 17) throw new IllegalArgumentException("Invalid amount on CSV row " + (i + 1));
            if (!cells[2].matches("[A-Z]{3}")) throw new IllegalArgumentException("Invalid currency on CSV row " + (i + 1));
            if (!Set.of("SUCCESS", "COMMITTED", "REJECTED").contains(cells[3].toUpperCase())) throw new IllegalArgumentException("Invalid external_status on CSV row " + (i + 1));
            LocalDate date;
            try { date = LocalDate.parse(cells[4]); } catch (DateTimeException error) { throw new IllegalArgumentException("Invalid settlement_date on CSV row " + (i + 1)); }
            rows.add(new ExternalRow(cells[0], amount.setScale(2), cells[2], cells[3].toUpperCase(), date));
        }
        return rows;
    }

    private static String sha256(byte[] input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input)); }
        catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }

    private record ExternalRow(String externalPaymentId, BigDecimal amount, String currency, String externalStatus, LocalDate settlementDate) {}
    public record RunView(UUID id, LocalDate settlementDate, int rowCount, long breakCount, Instant createdAt) {}
    public record ResolutionView(String resolution, String note, String operator, Instant createdAt) {}
    public record BreakView(UUID id, UUID runId, UUID paymentId, String externalPaymentId, String type, String details,
                            String status, long version, Instant createdAt, List<ResolutionView> resolutionHistory) {}
}
