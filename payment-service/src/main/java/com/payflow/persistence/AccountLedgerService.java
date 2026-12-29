package com.payflow.persistence;

import com.payflow.kernel.EntryDirection;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class AccountLedgerService {
    private static final int LEDGER_PAGE_SIZE = 50;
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

    public LedgerPage ledgerPage(UUID accountId, int page) {
        if (page < 0 || page > Integer.MAX_VALUE / LEDGER_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid ledger page");
        }
        if (accountId != null && !accounts.existsById(accountId)) {
            throw new NoSuchElementException("Account not found: " + accountId);
        }
        var request = PageRequest.of(page, LEDGER_PAGE_SIZE);
        var slice = accountId == null ? entries.findAllByOrderByCreatedAtDescIdDesc(request)
                : entries.findByAccountIdOrderByCreatedAtDescIdDesc(accountId, request);
        return new LedgerPage(slice.map(this::view).getContent(), slice.hasNext());
    }

    public JournalView journal(UUID id) {
        JournalTransactionEntity journal = journals.findById(id).orElseThrow(() -> new NoSuchElementException("Journal transaction not found: " + id));
        return new JournalView(journal.id, journal.paymentId, journal.type, journal.createdAt,
                entries.findByJournalIdOrderByCreatedAt(id).stream().map(this::view).toList());
    }

    public List<BalanceDifference> reconcileBalanceProjection() {
        return entries.balanceProjectionByAccount().stream().map(row -> {
            UUID accountId = (UUID) row[0];
            BigDecimal stored = ((BigDecimal) row[1]).setScale(2);
            BigDecimal calculated = ((BigDecimal) row[2]).setScale(2);
            return new BalanceDifference(accountId, stored, calculated, stored.subtract(calculated));
        }).filter(d -> d.difference().signum() != 0).toList();
    }

    private LedgerEntryView view(LedgerEntryEntity e) {
        return new LedgerEntryView(e.id, e.journalId, e.accountId, e.direction, e.amount, e.currency, e.createdAt);
    }

    public record AccountView(UUID id, String participant, String name, String currency, BigDecimal balance,
                              BigDecimal reservedBalance, BigDecimal availableBalance) {}
    public record LedgerEntryView(UUID id, UUID journalId, UUID accountId, EntryDirection direction,
                                  BigDecimal amount, String currency, Instant createdAt) {}
    public record LedgerPage(List<LedgerEntryView> entries, boolean hasNext) {}
    public record JournalView(UUID id, UUID paymentId, String type, Instant createdAt, List<LedgerEntryView> entries) {}
    public record BalanceDifference(UUID accountId, BigDecimal storedBalance, BigDecimal ledgerBalance, BigDecimal difference) {}
}

