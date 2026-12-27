package com.payflow.persistence;

import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.admin.fail-fast=false",
        "payflow.kafka.topics-enabled=false",
        "payflow.outbox.initial-delay-ms=3600000"
})
class SettlementListIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired SettlementService settlements;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManagerFactory entityManagerFactory;

    @Test
    void listBatchesPositionsAndPreservesWindowAndParticipantOrder() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        SettlementService.WindowView oldest = settlements.create(today.minusDays(2), "INR", "test");
        SettlementService.WindowView middle = settlements.create(today.minusDays(1), "INR", "test");
        SettlementService.WindowView newest = settlements.create(today, "INR", "test");
        insertPosition(oldest.id(), "BANK_B", "-2.00");
        insertPosition(oldest.id(), "BANK_A", "1.00");
        insertPosition(newest.id(), "BANK_A", "3.00");

        assertEquals(3, count("settlement_windows"));
        assertEquals(3, count("settlement_positions"));

        var baseline = settlements.list();
        assertEquals(3, baseline.size());
        assertEquals(newest.id(), baseline.get(0).id());
        assertEquals(middle.id(), baseline.get(1).id());
        assertEquals(oldest.id(), baseline.get(2).id());
        assertEquals(0, baseline.get(1).positions().size());
        assertEquals("BANK_A", baseline.get(0).positions().get(0).participant());
        assertEquals("BANK_A", baseline.get(2).positions().get(0).participant());
        assertEquals("BANK_B", baseline.get(2).positions().get(1).participant());
        assertEquals(new BigDecimal("1.00"), baseline.get(2).positions().get(0).netAmount());
        assertTrue(baseline.get(2).positions().get(1).netAmount().compareTo(new BigDecimal("-2.00")) == 0);

        SettlementService.WindowView added = settlements.create(today.minusDays(3), "INR", "test");
        insertPosition(added.id(), "BANK_C", "4.00");

        assertEquals(4, count("settlement_windows"));
        assertEquals(4, count("settlement_positions"));
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        List<SettlementService.WindowView> after;
        try {
            statistics.clear();
            after = settlements.list();
            assertEquals(2, statistics.getPrepareStatementCount(), "SQL statements for four settlement windows");
        } finally {
            statistics.setStatisticsEnabled(false);
        }
        assertEquals(4, after.size());
        assertEquals(added.id(), after.get(3).id());
        assertEquals("BANK_C", after.get(3).positions().get(0).participant());
    }

    private void insertPosition(UUID windowId, String participant, String amount) {
        jdbc.update("insert into settlement_positions (id, window_id, participant_code, net_amount, currency) values (?, ?, ?, ?, ?)",
                UUID.randomUUID(), windowId, participant, new BigDecimal(amount), "INR");
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }
}
