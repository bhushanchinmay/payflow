package com.payflow.api;

import com.payflow.persistence.AccountLedgerService;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class AccountLedgerController {
    private final AccountLedgerService service;
    AccountLedgerController(AccountLedgerService service) { this.service = service; }

    @GetMapping("/accounts") List<AccountLedgerService.AccountView> accounts() { return service.accounts(); }
    @GetMapping("/accounts/{id}") AccountLedgerService.AccountView account(@PathVariable UUID id) { return service.account(id); }
    @GetMapping("/accounts/{id}/balance") Map<String, Object> balance(@PathVariable UUID id) {
        var a = service.account(id);
        return Map.of("accountId", id, "balance", a.balance(), "reservedBalance", a.reservedBalance(), "availableBalance", a.availableBalance(), "currency", a.currency());
    }
    @GetMapping("/accounts/{id}/entries") List<AccountLedgerService.LedgerEntryView> entries(@PathVariable UUID id) { return service.entries(id); }
    @GetMapping("/ledger-entries")
    AccountLedgerService.LedgerPage ledgerPage(@RequestParam(required = false) UUID accountId,
                                               @RequestParam(defaultValue = "0") int page) {
        return service.ledgerPage(accountId, page);
    }
    @GetMapping("/journal-transactions/{id}") AccountLedgerService.JournalView journal(@PathVariable UUID id) { return service.journal(id); }
    @GetMapping("/balance-reconciliation") List<AccountLedgerService.BalanceDifference> balanceReconciliation() { return service.reconcileBalanceProjection(); }
}

