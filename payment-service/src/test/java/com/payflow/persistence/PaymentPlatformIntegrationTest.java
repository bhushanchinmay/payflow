package com.payflow.persistence;

import com.payflow.kernel.PaymentStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.admin.fail-fast=false",
        "payflow.kafka.topics-enabled=false",
        "payflow.outbox.initial-delay-ms=3600000"
})
class PaymentPlatformIntegrationTest {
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
    @Autowired AccountLedgerService ledger;
    @Autowired ReconciliationService reconciliation;

    @Test
    void paymentLifecycleIsAtomicIdempotentConcurrentAndReconcilable() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); return payments.create("concurrent-1", BANK_A, BANK_B, new BigDecimal("9000.00"), "INR", "test"); });
            var second = executor.submit(() -> { start.await(); return payments.create("concurrent-2", BANK_A, BANK_B, new BigDecimal("9000.00"), "INR", "test"); });
            start.countDown();
            List<PaymentService.PaymentView> results = List.of(first.get(), second.get());
            assertEquals(1, results.stream().filter(p -> p.status() == PaymentStatus.SENT).count());
            assertEquals(1, results.stream().filter(p -> p.status() == PaymentStatus.REJECTED).count());

            PaymentService.PaymentView winner = results.stream().filter(p -> p.status() == PaymentStatus.SENT).findFirst().orElseThrow();
            assertEquals(winner.id(), payments.create(winner.id().equals(first.get().id()) ? "concurrent-1" : "concurrent-2",
                    BANK_A, BANK_B, new BigDecimal("9000.00"), "INR", "test").id());
            payments.applyRailResult(UUID.randomUUID(), winner.id(), "SUCCESS", "test");
            payments.applyRailResult(UUID.randomUUID(), winner.id(), "SUCCESS", "duplicate-with-new-id");
            assertEquals(PaymentStatus.COMMITTED, payments.get(winner.id()).status());
            assertEquals(3, payments.ledger(winner.id()).size());
            assertTrue(ledger.reconcileBalanceProjection().isEmpty());

            payments.reverse(winner.id(), "reverse-1", "test");
            assertEquals(PaymentStatus.REVERSED, payments.get(winner.id()).status());
            assertEquals(5, payments.ledger(winner.id()).size());
            assertTrue(ledger.reconcileBalanceProjection().isEmpty());
        }

        PaymentService.PaymentView unknown = payments.create("unknown-1", BANK_A, BANK_B, new BigDecimal("10.00"), "INR", "test");
        // Only fails where the system clock is finer than PostgreSQL's microseconds, such as Linux.
        assertEquals(unknown.createdAt(), payments.get(unknown.id()).createdAt());
        payments.applyRailResult(UUID.randomUUID(), unknown.id(), "TIMEOUT", "test");
        assertEquals(PaymentStatus.UNKNOWN, payments.get(unknown.id()).status());
        assertTrue(ledger.account(BANK_A).reservedBalance().compareTo(BigDecimal.ZERO) > 0);

        LocalDate date = unknown.createdAt().atZone(ZoneOffset.UTC).toLocalDate();
        byte[] matching = csv(unknown.externalPaymentId(), "10.00", "INR", "SUCCESS", date);
        ReconciliationService.RunView run = reconciliation.importCsv(matching, "test");
        assertEquals(PaymentStatus.COMMITTED, payments.get(unknown.id()).status());
        assertEquals(0, run.breakCount());
        assertEquals(run.id(), reconciliation.importCsv(matching, "test").id());

        reconciliation.importCsv(csv(unknown.externalPaymentId(), "11.00", "INR", "SUCCESS", date), "test");
        assertTrue(reconciliation.listBreaks().stream().anyMatch(b -> b.type().equals("AMOUNT_MISMATCH")));
    }

    @Test
    void acceptsTheLongestAllowedIdempotencyKey() {
        String createKey = "c".repeat(200);
        PaymentService.PaymentView payment = payments.create(createKey, BANK_A, BANK_B, new BigDecimal("1.00"), "INR", "test");
        assertEquals(PaymentStatus.SENT, payment.status());
        payments.applyRailResult(UUID.randomUUID(), payment.id(), "SUCCESS", createKey);
        payments.reverse(payment.id(), "r".repeat(200), "test");
        assertEquals(PaymentStatus.REVERSED, payments.get(payment.id()).status());
    }

    private static byte[] csv(String id, String amount, String currency, String status, LocalDate date) {
        return ("external_payment_id,amount,currency,external_status,settlement_date\n" +
                id + "," + amount + "," + currency + "," + status + "," + date + "\n").getBytes(StandardCharsets.UTF_8);
    }
}
