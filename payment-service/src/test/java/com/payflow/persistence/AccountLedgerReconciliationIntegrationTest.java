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

import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.admin.fail-fast=false",
        "payflow.kafka.topics-enabled=false",
        "payflow.outbox.initial-delay-ms=3600000"
})
class AccountLedgerReconciliationIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired AccountLedgerService ledger;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManagerFactory entityManagerFactory;

    @Test
    void reconcilesMoreThanOneHundredAccountsWithGroupedReads() {
        SeedExpectations expected = seedAccounts();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();

        var differences = ledger.reconcileBalanceProjection();

        assertEquals(1, statistics.getPrepareStatementCount());
        assertEquals(expected.differences().size(), differences.size());
        Map<UUID, AccountLedgerService.BalanceDifference> actual = differences.stream()
                .collect(java.util.stream.Collectors.toMap(AccountLedgerService.BalanceDifference::accountId, difference -> difference));
        expected.differences().forEach((accountId, difference) -> {
            AccountLedgerService.BalanceDifference row = actual.get(accountId);
            assertEquals(difference.setScale(2), row.difference());
            assertEquals(expected.ledgerBalances().get(accountId).setScale(2), row.ledgerBalance());
        });
    }

    private SeedExpectations seedAccounts() {
        Map<UUID, BigDecimal> expectedDifferences = new HashMap<>();
        Map<UUID, BigDecimal> expectedLedgerBalances = new HashMap<>();
        java.sql.Timestamp now = java.sql.Timestamp.from(Instant.now());
        UUID zeroEntryAccount = id("zero-entry-account");
        insertAccount(zeroEntryAccount, 0, new BigDecimal("1.00"));
        expectedDifferences.put(zeroEntryAccount, new BigDecimal("1.00"));
        expectedLedgerBalances.put(zeroEntryAccount, BigDecimal.ZERO);

        for (int index = 1; index <= 100; index++) {
            UUID accountId = id("reconciliation-account-" + index);
            BigDecimal credit = BigDecimal.valueOf(10000L + index, 2);
            BigDecimal debit = BigDecimal.valueOf(index % 3 == 0 ? 2500 : 0, 2);
            BigDecimal calculated = credit.subtract(debit);
            BigDecimal stored = index % 2 == 0 ? calculated : calculated.add(new BigDecimal("0.01"));
            insertAccount(accountId, index, stored);
            expectedLedgerBalances.put(accountId, calculated);

            UUID journalId = id("reconciliation-journal-" + index);
            String type = switch (index % 3) {
                case 0 -> "OPENING";
                case 1 -> "PAYMENT";
                default -> "REVERSAL";
            };
            jdbc.update("insert into journal_transactions(id, payment_id, type, created_at) values (?, null, ?, ?)",
                    journalId, type, now);
            jdbc.update("insert into ledger_entries(id, journal_id, account_id, direction, amount, currency, created_at) values (?, ?, ?, 'CREDIT', ?, 'INR', ?)",
                    id("reconciliation-credit-" + index), journalId, accountId, credit, now);
            if (debit.signum() != 0) {
                jdbc.update("insert into ledger_entries(id, journal_id, account_id, direction, amount, currency, created_at) values (?, ?, ?, 'DEBIT', ?, 'INR', ?)",
                        id("reconciliation-debit-" + index), journalId, accountId, debit, now);
            }
            if (index % 2 != 0) expectedDifferences.put(accountId, new BigDecimal("0.01"));
        }
        return new SeedExpectations(expectedDifferences, expectedLedgerBalances);
    }

    private void insertAccount(UUID accountId, int index, BigDecimal balance) {
        UUID participantId = id("reconciliation-participant-" + index);
        jdbc.update("insert into participants(id, code) values (?, ?)", participantId, "RECON_" + index);
        jdbc.update("insert into accounts(id, participant_id, name, currency, balance, reserved_balance) values (?, ?, ?, 'INR', ?, 0)",
                accountId, participantId, "RECON_ACCOUNT_" + index, balance);
    }

    private static UUID id(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private record SeedExpectations(Map<UUID, BigDecimal> differences, Map<UUID, BigDecimal> ledgerBalances) {}
}
