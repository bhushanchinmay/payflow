package com.payflow.kernel;

import java.util.List;
import java.util.UUID;

public final class LedgerPostings {
    private LedgerPostings() {}

    public static JournalTransaction payment(UUID sender, UUID receiver, UUID feeRevenue, Money amount, Money fee) {
        return new JournalTransaction(List.of(
                new JournalEntry(sender, EntryDirection.DEBIT, amount.add(fee)),
                new JournalEntry(receiver, EntryDirection.CREDIT, amount),
                new JournalEntry(feeRevenue, EntryDirection.CREDIT, fee)
        ));
    }

    public static JournalTransaction reversal(UUID sender, UUID receiver, Money amount) {
        return new JournalTransaction(List.of(
                new JournalEntry(receiver, EntryDirection.DEBIT, amount),
                new JournalEntry(sender, EntryDirection.CREDIT, amount)
        ));
    }
}

