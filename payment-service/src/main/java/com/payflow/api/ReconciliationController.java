package com.payflow.api;

import com.payflow.persistence.ReconciliationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class ReconciliationController {
    private final ReconciliationService reconciliation;
    ReconciliationController(ReconciliationService reconciliation) { this.reconciliation = reconciliation; }

    @PostMapping("/reconciliation-runs")
    ReconciliationService.RunView importCsv(@RequestPart("file") MultipartFile file, Authentication auth) throws IOException {
        if (file.isEmpty()) throw new IllegalArgumentException("CSV file is required");
        return reconciliation.importCsv(file.getBytes(), auth.getName());
    }
    @GetMapping("/reconciliation-runs") List<ReconciliationService.RunView> runs() { return reconciliation.listRuns(); }
    @GetMapping("/reconciliation-runs/{id}") ReconciliationService.RunView run(@PathVariable UUID id) { return reconciliation.getRun(id); }
    @GetMapping("/reconciliation-breaks") List<ReconciliationService.BreakView> breaks() { return reconciliation.listBreaks(); }
    @PostMapping("/reconciliation-breaks/{id}/resolutions")
    ReconciliationService.BreakView resolve(@PathVariable UUID id, @Valid @RequestBody ResolutionRequest request, Authentication auth) {
        return reconciliation.resolve(id, request.resolution, request.note, request.version, auth.getName());
    }
    record ResolutionRequest(@NotBlank String resolution, @NotBlank String note, long version) {}
}

