package com.payflow.persistence;

import com.payflow.kernel.PaymentStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.admin.fail-fast=false",
        "payflow.kafka.topics-enabled=false",
        "payflow.outbox.initial-delay-ms=3600000"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SettlementReconciliationIntegrationTest {
    private static final UUID BANK_A = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID BANK_B = UUID.fromString("00000000-0000-0000-0000-000000000201");
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired PaymentService payments;
    @Autowired SettlementService settlements;
    @Autowired ReconciliationService reconciliation;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManagerFactory entityManagerFactory;
    @LocalServerPort int port;

    @Test
    @Order(1)
    void settlementRefusesPendingAndFutureDates() {
        PaymentService.PaymentView pending = payments.create("settlement-pending", BANK_A, BANK_B,
                new BigDecimal("10.00"), "INR", "test");
        LocalDate date = pending.createdAt().atZone(ZoneOffset.UTC).toLocalDate();
        SettlementService.WindowView window = settlements.create(date, "INR", "test");
        assertThrows(IllegalStateException.class, () -> settlements.close(window.id(), "test"));
        payments.applyRailResult(UUID.randomUUID(), pending.id(), "REJECTED", "test");
        SettlementService.WindowView future = settlements.create(date.plusDays(1), "INR", "test");
        assertThrows(IllegalArgumentException.class, () -> settlements.close(future.id(), "test"));
    }

    @Test
    @Order(3)
    void settlementUsesPaymentAndReversalJournals() {
        PaymentService.PaymentView payment = payments.create("settlement-reversal", BANK_A, BANK_B,
                new BigDecimal("10.00"), "INR", "test");
        payments.applyRailResult(UUID.randomUUID(), payment.id(), "SUCCESS", "test");
        payments.reverse(payment.id(), "settlement-reversal-key", "test");
        assertEquals(PaymentStatus.REVERSED, payments.get(payment.id()).status());
        LocalDate date = payment.createdAt().atZone(ZoneOffset.UTC).toLocalDate();
        SettlementService.WindowView window = settlements.create(date, "INR", "test");
        SettlementService.WindowView closed = settlements.close(window.id(), "test");
        assertEquals("CLOSED", closed.status());
        assertTrue(closed.positions().stream().anyMatch(p -> p.participant().equals("BANK_B")
                && p.netAmount().compareTo(BigDecimal.ZERO) == 0));
        assertEquals(closed, settlements.close(window.id(), "test"));
        assertEquals(payment.id(), payments.create("settlement-reversal", BANK_A, BANK_B,
                new BigDecimal("10.00"), "INR", "test").id());
        assertThrows(IllegalStateException.class, () -> payments.create("settlement-after-close", BANK_A, BANK_B,
                new BigDecimal("1.00"), "INR", "test"));
        assertThrows(DataAccessException.class,
                () -> jdbc.update("update ledger_entries set amount = amount where id = ?",
                        UUID.fromString("00000000-0000-0000-0000-000000000011")));
    }

    @Test
    @Order(2)
    void reconciliationCountsRecurringBreaksAndReopensResolvedBreak() {
        PaymentService.PaymentView payment = payments.create("reconciliation-recurrence", BANK_A, BANK_B,
                new BigDecimal("10.00"), "INR", "test");
        payments.applyRailResult(UUID.randomUUID(), payment.id(), "SUCCESS", "test");
        LocalDate date = payment.createdAt().atZone(ZoneOffset.UTC).toLocalDate();
        ReconciliationService.RunView first = reconciliation.importCsv(csv(payment.externalPaymentId(), "11.00", date, "COMMITTED"), "test");
        ReconciliationService.BreakView breakView = reconciliation.listBreaks().stream()
                .filter(b -> b.type().equals("AMOUNT_MISMATCH")).findFirst().orElseThrow();
        reconciliation.resolve(breakView.id(), "ACCEPTED", "reviewed", breakView.version(), "test");
        ReconciliationService.RunView second = reconciliation.importCsv(csv(payment.externalPaymentId(), "12.00", date, "COMMITTED"), "test");
        assertEquals(1, first.breakCount());
        assertEquals(1, second.breakCount());
        assertEquals("OPEN", reconciliation.listBreaks().stream().filter(b -> b.id().equals(breakView.id())).findFirst().orElseThrow().status());
        payments.reverse(payment.id(), "reconciliation-recurrence-reversal", "test");
    }

    @Test
    @Order(4)
    void httpAuthorizationAllowsAuditorReadsOnly() {
        String base = "http://localhost:" + port + "/api/v1/settlement-windows";
        assertEquals(HttpStatus.UNAUTHORIZED, http.getForEntity(base, String.class).getStatusCode());
        assertEquals(HttpStatus.OK, http.withBasicAuth("auditor", "auditor-local").getForEntity(base, String.class).getStatusCode());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<String> request = new HttpEntity<>("{\"businessDate\":\"" + LocalDate.now(ZoneOffset.UTC) + "\",\"currency\":\"INR\"}", headers);
        assertEquals(HttpStatus.FORBIDDEN, http.withBasicAuth("auditor", "auditor-local")
                .postForEntity(base, request, String.class).getStatusCode());
    }

    @Test
    @Order(5)
    void malformedCsvIsRejectedBeforeRunIsSaved() {
        int runs = reconciliation.listRuns().size();
        assertThrows(IllegalArgumentException.class, () -> reconciliation.importCsv(
                csv("", "10.00", LocalDate.now(ZoneOffset.UTC)), "test"));
        assertEquals(runs, reconciliation.listRuns().size());
    }

    @Test
    @Order(6)
    void listRunsCountsBreaksInOneQueryAndKeepsSharedBreakLinks() {
        UUID runWithBreak = UUID.randomUUID();
        UUID runWithSharedBreak = UUID.randomUUID();
        UUID runWithoutBreak = UUID.randomUUID();
        UUID breakId = UUID.randomUUID();
        Instant createdAt = Instant.now();
        LocalDate date = LocalDate.now(ZoneOffset.UTC);
        insertRun(runWithBreak, "count-test-one", date, createdAt);
        insertRun(runWithSharedBreak, "count-test-two", date, createdAt.plusSeconds(1));
        insertRun(runWithoutBreak, "count-test-zero", date, createdAt.plusSeconds(2));
        jdbc.update("insert into reconciliation_breaks (id, run_id, external_payment_id, break_type, details, status, dedupe_key, version, created_at) " +
                        "values (?, ?, ?, ?, ?, ?, ?, 0, ?)", breakId, runWithBreak, "shared-payment", "AMOUNT_MISMATCH", "details", "OPEN", "count-test-break", Timestamp.from(createdAt));
        jdbc.update("insert into reconciliation_run_breaks (run_id, break_id, created_at) values (?, ?, ?), (?, ?, ?)",
                runWithBreak, breakId, Timestamp.from(createdAt), runWithSharedBreak, breakId, Timestamp.from(createdAt.plusSeconds(1)));

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        List<ReconciliationService.RunView> listed;
        long statements;
        try {
            statistics.clear();
            listed = reconciliation.listRuns();
            statements = statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }

        assertEquals(1, listed.stream().filter(run -> run.id().equals(runWithBreak)).findFirst().orElseThrow().breakCount());
        assertEquals(1, listed.stream().filter(run -> run.id().equals(runWithSharedBreak)).findFirst().orElseThrow().breakCount());
        assertEquals(0, listed.stream().filter(run -> run.id().equals(runWithoutBreak)).findFirst().orElseThrow().breakCount());
        assertEquals(2, statements, "SQL statements for listing " + listed.size() + " runs");
    }

    @Test
    @Order(7)
    void ledgerPageRequiresAuthenticationAndBoundsTheEntries() {
        String base = "http://localhost:" + port + "/api/v1/ledger-entries";
        var auditor = http.withBasicAuth("auditor", "auditor-local");
        assertEquals(HttpStatus.UNAUTHORIZED,
                http.getForEntity(base, String.class).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED,
                http.withBasicAuth("auditor", "incorrect").getForEntity(base, String.class).getStatusCode());
        assertEquals(HttpStatus.OK,
                http.withBasicAuth("operator", "operator-local").getForEntity(base, String.class).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN,
                auditor.postForEntity(base, HttpEntity.EMPTY, String.class).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,
                auditor.getForEntity(base + "?page=-1", String.class).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,
                auditor.getForEntity(base + "?accountId=" + UUID.randomUUID(), String.class).getStatusCode());

        int count = jdbc.queryForObject("select count(*) from ledger_entries where account_id = ?", Integer.class, BANK_A);
        jdbc.update("""
                insert into ledger_entries(id,journal_id,account_id,direction,amount,currency,created_at)
                select md5('ledger-page-' || i)::uuid, '00000000-0000-0000-0000-000000000001',
                       ?, 'CREDIT', 1, 'INR', '2025-01-01T00:00:00Z'
                from generate_series(1, 51) i
                """, BANK_A);
        String filtered = base + "?accountId=" + BANK_A;
        var first = auditor.getForEntity(filtered, AccountLedgerService.LedgerPage.class);
        var second = auditor.getForEntity(filtered + "&page=1", AccountLedgerService.LedgerPage.class);
        assertEquals(HttpStatus.OK, first.getStatusCode());
        assertEquals(HttpStatus.OK, second.getStatusCode());
        assertEquals(50, first.getBody().entries().size());
        assertEquals(count + 1, second.getBody().entries().size());
        assertTrue(first.getBody().hasNext());
        assertFalse(second.getBody().hasNext());
        var returned = java.util.stream.Stream.concat(first.getBody().entries().stream(),
                second.getBody().entries().stream()).toList();
        assertTrue(returned.stream().allMatch(entry -> entry.accountId().equals(BANK_A)));
        assertEquals(count + 51, returned.stream().map(AccountLedgerService.LedgerEntryView::id).distinct().count());
        var expected = jdbc.queryForList("""
                select id from ledger_entries where account_id = ? order by created_at desc, id desc
                """, UUID.class, BANK_A);
        assertEquals(expected, returned.stream().map(AccountLedgerService.LedgerEntryView::id).toList());
    }

    private void insertRun(UUID id, String hash, LocalDate date, Instant createdAt) {
        jdbc.update("insert into reconciliation_runs (id, input_hash, settlement_date, row_count, created_at) values (?, ?, ?, 1, ?)",
                id, hash, date, Timestamp.from(createdAt));
    }

    private static byte[] csv(String id, String amount, LocalDate date) {
        return csv(id, amount, date, "SUCCESS");
    }

    private static byte[] csv(String id, String amount, LocalDate date, String status) {
        return ("external_payment_id,amount,currency,external_status,settlement_date\n" +
                id + "," + amount + ",INR," + status + "," + date + "\n").getBytes(StandardCharsets.UTF_8);
    }
}
