package com.payflow.kernel;

import java.math.BigDecimal;
import java.util.List;

public record JournalTransaction(List<JournalEntry> entries) {
    public JournalTransaction {
        entries = List.copyOf(entries);
        if (entries.size() < 2) throw new IllegalArgumentException("At least two entries are required");
        BigDecimal debits = total(entries, EntryDirection.DEBIT);
        BigDecimal credits = total(entries, EntryDirection.CREDIT);
        if (debits.compareTo(credits) != 0) throw new IllegalArgumentException("Journal transaction is not balanced");
    }

    private static BigDecimal total(List<JournalEntry> entries, EntryDirection direction) {
        return entries.stream().filter(e -> e.direction() == direction).map(e -> e.money().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}

