package com.payflow.persistence;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.admin.fail-fast=false",
        "payflow.kafka.topics-enabled=false",
        "payflow.outbox.initial-delay-ms=3600000",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
class ReconciliationBreakListQueryCountIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired ReconciliationService reconciliation;
    @Autowired JdbcTemplate jdbc;
    @Autowired jakarta.persistence.EntityManagerFactory entityManagerFactory;

    @Test
    void listsBreaksAndHistoriesWithOneGroupedRead() {
        UUID firstRun = UUID.randomUUID();
        UUID secondRun = UUID.randomUUID();
        UUID newestBreak = UUID.randomUUID();
        UUID oldestBreak = UUID.randomUUID();
        UUID emptyHistoryBreak = UUID.randomUUID();
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        insertRun(firstRun, base);
        insertRun(secondRun, base.plusSeconds(1));
        insertBreak(oldestBreak, firstRun, "oldest", base.plusSeconds(10));
        insertBreak(emptyHistoryBreak, firstRun, "empty", base.plusSeconds(20));
        insertBreak(newestBreak, secondRun, "newest", base.plusSeconds(30));
        insertResolution(newestBreak, "FIRST", "first note", "alice", base.plusSeconds(31));
        insertResolution(newestBreak, "SECOND", "second note", "bob", base.plusSeconds(32));
        insertResolution(oldestBreak, "ONLY", "only note", "carol", base.plusSeconds(33));
        for (int index = 0; index < 100; index++) {
            insertBreak(UUID.randomUUID(), firstRun, "bulk-" + index, base.minusSeconds(index + 1));
        }

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        long countBefore = statistics.getPrepareStatementCount();

        List<ReconciliationService.BreakView> result = reconciliation.listBreaks();

        long countAfter = statistics.getPrepareStatementCount();
        assertEquals(0, countBefore);
        assertEquals(1, countAfter - countBefore);
        assertEquals(103, result.size());
        assertEquals(List.of("newest", "empty", "oldest"), result.stream().limit(3)
                .map(ReconciliationService.BreakView::externalPaymentId).toList());
        assertEquals(List.of("FIRST", "SECOND"), result.getFirst().resolutionHistory().stream()
                .map(ReconciliationService.ResolutionView::resolution).toList());
        assertTrue(result.get(1).resolutionHistory().isEmpty());
        assertEquals(List.of("ONLY"), result.get(2).resolutionHistory().stream()
                .map(ReconciliationService.ResolutionView::resolution).toList());
    }

    private void insertRun(UUID id, Instant createdAt) {
        jdbc.update("insert into reconciliation_runs(id, input_hash, settlement_date, row_count, created_at) values (?, ?, ?, ?, ?)",
                id, id.toString(), java.sql.Date.valueOf("2026-01-01"), 1, Timestamp.from(createdAt));
    }

    private void insertBreak(UUID id, UUID runId, String externalPaymentId, Instant createdAt) {
        jdbc.update("insert into reconciliation_breaks(id, run_id, external_payment_id, break_type, details, status, dedupe_key, created_at) " +
                        "values (?, ?, ?, ?, ?, ?, ?, ?)", id, runId, externalPaymentId, "TEST", "details", "OPEN",
                id.toString(), Timestamp.from(createdAt));
    }

    private void insertResolution(UUID breakId, String resolution, String note, String operator, Instant createdAt) {
        jdbc.update("insert into break_resolutions(id, break_id, resolution, note, operator_name, created_at) values (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), breakId, resolution, note, operator, Timestamp.from(createdAt));
    }
}
