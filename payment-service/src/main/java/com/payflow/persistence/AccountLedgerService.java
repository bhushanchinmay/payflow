package com.payflow.persistence;

import com.payflow.kernel.EntryDirection;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class AccountLedgerService {
    private final AccountRepository accounts;
    private final LedgerEntryRepository entries;
    private final JournalTransactionRepository journals;

    public AccountLedgerService(AccountRepository accounts, LedgerEntryRepository entries, JournalTransactionRepository journals) {
        this.accounts = accounts; this.entries = entries; this.journals = journals;
    }

    public AccountView account(UUID id) {
        AccountEntity a = accounts.findById(id).orElseThrow(() -> new NoSuchElementException("Account not found: " + id));
        return new AccountView(a.id, accounts.participantCode(id), a.name, a.currency, a.balance, a.reservedBalance, a.availableBalance());
    }

    public List<AccountView> accounts() {
        return accounts.findAllWithParticipants().stream()
                .map(a -> new AccountView(a.getId(), a.getParticipant(), a.getName(), a.getCurrency(),
                        a.getBalance(), a.getReservedBalance(), a.getBalance().subtract(a.getReservedBalance())))
                .toList();
    }

    public List<LedgerEntryView> entries(UUID accountId) {
        account(accountId);
        return entries.findByAccountIdOrderByCreatedAt(accountId).stream().map(this::view).toList();
    }

    public JournalView journal(UUID id) {
        JournalTransactionEntity journal = journals.findById(id).orElseThrow(() -> new NoSuchElementException("Journal transaction not found: " + id));
        return new JournalView(journal.id, journal.paymentId, journal.type, journal.createdAt,
                entries.findByJournalIdOrderByCreatedAt(id).stream().map(this::view).toList());
    }

    public List<BalanceDifference> reconcileBalanceProjection() {
        return accounts.findAll().stream().map(account -> {
            BigDecimal calculated = entries.findByAccountIdOrderByCreatedAt(account.id).stream()
                    .map(e -> e.direction == EntryDirection.CREDIT ? e.amount : e.amount.negate())
                    .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2);
            return new BalanceDifference(account.id, account.balance, calculated, account.balance.subtract(calculated));
        }).filter(d -> d.difference().signum() != 0).toList();
    }

    private LedgerEntryView view(LedgerEntryEntity e) {
        return new LedgerEntryView(e.id, e.journalId, e.accountId, e.direction, e.amount, e.currency, e.createdAt);
    }

    public record AccountView(UUID id, String participant, String name, String currency, BigDecimal balance,
                              BigDecimal reservedBalance, BigDecimal availableBalance) {}
    public record LedgerEntryView(UUID id, UUID journalId, UUID accountId, EntryDirection direction,
                                  BigDecimal amount, String currency, Instant createdAt) {}
    public record JournalView(UUID id, UUID paymentId, String type, Instant createdAt, List<LedgerEntryView> entries) {}
    public record BalanceDifference(UUID accountId, BigDecimal storedBalance, BigDecimal ledgerBalance, BigDecimal difference) {}
}

