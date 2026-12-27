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

import java.math.BigDecimal;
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
class AccountLedgerQueryCountIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired AccountLedgerService ledger;
    @Autowired JdbcTemplate jdbc;
    @Autowired jakarta.persistence.EntityManagerFactory entityManagerFactory;

    @Test
    void accountsReadsAllAccountsAndParticipantsWithoutNPlusOneQueries() {
        for (int i = 0; i < 101; i++) {
            UUID participantId = UUID.randomUUID();
            UUID accountId = UUID.randomUUID();
            jdbc.update("insert into participants(id, code) values (?, ?)", participantId, "TEST_" + i);
            jdbc.update("insert into accounts(id, participant_id, name, currency, balance, reserved_balance, version) values (?, ?, ?, ?, ?, ?, 0)",
                    accountId, participantId, "Test account " + i, "INR", new BigDecimal("100.00"), new BigDecimal("12.50"));
        }

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        List<AccountLedgerService.AccountView> result = ledger.accounts();

        assertEquals(105, result.size());
        assertTrue(result.stream().allMatch(account -> account.participant() != null));
        for (int i = 0; i < 101; i++) {
            int index = i;
            AccountLedgerService.AccountView account = result.stream()
                    .filter(candidate -> candidate.name().equals("Test account " + index))
                    .findFirst().orElseThrow();
            assertEquals("TEST_" + index, account.participant());
            assertEquals(new BigDecimal("87.50"), account.availableBalance());
        }
        assertEquals(1, statistics.getPrepareStatementCount());
    }
}
