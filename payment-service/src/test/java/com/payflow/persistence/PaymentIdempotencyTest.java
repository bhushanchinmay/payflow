package com.payflow.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PaymentIdempotencyTest {
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final ReversalRepository reversals = mock(ReversalRepository.class);
    private final PaymentService service = new PaymentService(mock(AccountRepository.class), payments,
            mock(PaymentTimelineRepository.class), mock(JournalTransactionRepository.class),
            mock(LedgerEntryRepository.class), reversals, mock(AuditRecordRepository.class),
            mock(OutboxEventRepository.class), mock(ProcessedEventRepository.class), new ObjectMapper(),
            new SimpleMeterRegistry(), mock(SettlementGuard.class), mock(PlatformTransactionManager.class));
    private final UUID source = UUID.randomUUID();
    private final UUID destination = UUID.randomUUID();
    private final PaymentEntity payment = new PaymentEntity(UUID.randomUUID(), "same-key", source, destination,
            new BigDecimal("100.00"), new BigDecimal("1.00"), "INR", "v1", Instant.now());

    @Test
    void rejectsSameKeyWithDifferentRequest() {
        when(payments.findByIdempotencyKey("same-key")).thenReturn(Optional.of(payment));

        assertThrows(IllegalArgumentException.class,
                () -> service.create("same-key", source, destination, new BigDecimal("900.00"), "INR", "operator"));
    }

    @Test
    void returnsSamePaymentForSameRequest() {
        when(payments.findByIdempotencyKey("same-key")).thenReturn(Optional.of(payment));

        assertEquals(payment.id, service.create("same-key", source, destination,
                new BigDecimal("100.0"), "INR", "operator").id());
    }

    @Test
    void rejectsReversalKeyReusedForAnotherPayment() {
        when(reversals.findByIdempotencyKey("reverse-key")).thenReturn(Optional.of(
                new ReversalEntity(UUID.randomUUID(), payment.id, "reverse-key", UUID.randomUUID(), Instant.now())));

        assertThrows(IllegalArgumentException.class,
                () -> service.reverse(UUID.randomUUID(), "reverse-key", "operator"));
    }

    @Test
    void returnsSamePaymentForRepeatedReversal() {
        when(reversals.findByIdempotencyKey("reverse-key")).thenReturn(Optional.of(
                new ReversalEntity(UUID.randomUUID(), payment.id, "reverse-key", UUID.randomUUID(), Instant.now())));
        when(payments.findById(payment.id)).thenReturn(Optional.of(payment));

        assertEquals(payment.id, service.reverse(payment.id, "reverse-key", "operator").id());
    }
}
