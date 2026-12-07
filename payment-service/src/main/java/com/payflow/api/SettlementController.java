package com.payflow.api;

import com.payflow.persistence.SettlementService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/settlement-windows")
class SettlementController {
    private final SettlementService settlements;
    SettlementController(SettlementService settlements) { this.settlements = settlements; }
    @PostMapping SettlementService.WindowView create(@Valid @RequestBody CreateWindow request, Authentication auth) {
        return settlements.create(request.businessDate, request.currency, auth.getName());
    }
    @PostMapping("/{id}/close") SettlementService.WindowView close(@PathVariable UUID id, Authentication auth) { return settlements.close(id, auth.getName()); }
    @GetMapping("/{id}") SettlementService.WindowView get(@PathVariable UUID id) { return settlements.get(id); }
    @GetMapping List<SettlementService.WindowView> list() { return settlements.list(); }
    record CreateWindow(@NotNull LocalDate businessDate, @NotBlank String currency) {}
}

