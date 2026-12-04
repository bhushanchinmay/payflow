package com.payflow.kernel;

import java.util.UUID;

public record JournalEntry(UUID accountId, EntryDirection direction, Money money) {
    public JournalEntry {
        if (accountId == null || direction == null || money == null) throw new IllegalArgumentException("Journal entry fields are required");
        if (money.amount().signum() <= 0) throw new IllegalArgumentException("Journal entry amount must be positive");
    }
}

