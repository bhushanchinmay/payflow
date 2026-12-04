package com.payflow.kernel;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class FinancialKernelTest {
    @Test
    void moneyRejectsUnsupportedCurrencyAndExcessScale() {
        assertThrows(IllegalArgumentException.class, () -> new Money(new BigDecimal("1.001"), Money.INR));
        assertThrows(IllegalArgumentException.class, () -> new Money(new BigDecimal("1.00"), Currency.getInstance("USD")));
        assertEquals(new BigDecimal("1.00"), Money.inr("1").amount());
    }

    @ParameterizedTest
    @MethodSource("fees")
    void calculatesFeeBoundaries(String amount, String fee) {
        assertEquals(Money.inr(fee), FeePolicy.calculate(Money.inr(amount)));
    }

    static Stream<Arguments> fees() {
        return Stream.of(
                Arguments.of("1.00", "1.00"),
                Arguments.of("400.00", "1.00"),
                Arguments.of("402.00", "1.01"),
                Arguments.of("1000.00", "2.50"),
                Arguments.of("10000.00", "25.00"),
                Arguments.of("100000.00", "25.00")
        );
    }

    @Test
    void allowsOnlyDocumentedTransitions() {
        Map<PaymentStatus, List<PaymentStatus>> allowed = Map.of(
                PaymentStatus.RECEIVED, List.of(PaymentStatus.RESERVED, PaymentStatus.REJECTED),
                PaymentStatus.RESERVED, List.of(PaymentStatus.SENT, PaymentStatus.REJECTED),
                PaymentStatus.SENT, List.of(PaymentStatus.COMMITTED, PaymentStatus.REJECTED, PaymentStatus.UNKNOWN),
                PaymentStatus.UNKNOWN, List.of(PaymentStatus.COMMITTED, PaymentStatus.REJECTED),
                PaymentStatus.COMMITTED, List.of(PaymentStatus.REVERSED)
        );
        for (PaymentStatus from : PaymentStatus.values()) {
            for (PaymentStatus to : PaymentStatus.values()) {
                assertEquals(allowed.getOrDefault(from, List.of()).contains(to), from.canTransitionTo(to), from + " -> " + to);
            }
        }
    }

    @Test
    void acceptsBalancedPaymentAndRejectsUnbalancedJournal() {
        UUID sender = UUID.randomUUID();
        UUID receiver = UUID.randomUUID();
        UUID fee = UUID.randomUUID();
        JournalTransaction transaction = LedgerPostings.payment(sender, receiver, fee, Money.inr("1000"), Money.inr("2.50"));
        assertEquals(3, transaction.entries().size());

        assertThrows(IllegalArgumentException.class, () -> new JournalTransaction(List.of(
                new JournalEntry(sender, EntryDirection.DEBIT, Money.inr("10")),
                new JournalEntry(receiver, EntryDirection.CREDIT, Money.inr("9"))
        )));
    }

    @Test
    void reversalDoesNotModifyOriginalEntries() {
        UUID sender = UUID.randomUUID();
        UUID receiver = UUID.randomUUID();
        UUID fee = UUID.randomUUID();
        JournalTransaction original = LedgerPostings.payment(sender, receiver, fee, Money.inr("100"), Money.inr("1"));
        List<JournalEntry> snapshot = new ArrayList<>(original.entries());

        JournalTransaction reversal = LedgerPostings.reversal(sender, receiver, Money.inr("100"));

        assertEquals(snapshot, original.entries());
        assertEquals(2, reversal.entries().size());
    }

    @Test
    void settlementPositionsSumToZero() {
        Map<String, BigDecimal> positions = SettlementCalculator.netPositions(List.of(
                new SettlementCalculator.Transfer("BANK_A", "BANK_B", new BigDecimal("100.00")),
                new SettlementCalculator.Transfer("BANK_B", "BANK_A", new BigDecimal("30.00"))
        ));
        assertEquals(new BigDecimal("-70.00"), positions.get("BANK_A"));
        assertEquals(new BigDecimal("70.00"), positions.get("BANK_B"));
        assertEquals(0, positions.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(BigDecimal.ZERO));
    }
}
