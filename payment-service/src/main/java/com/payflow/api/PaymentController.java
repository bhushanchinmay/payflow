package com.payflow.api;

import com.payflow.persistence.PaymentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController {
    private final PaymentService payments;
    PaymentController(PaymentService payments) { this.payments = payments; }

    @PostMapping
    ResponseEntity<PaymentResponse> create(@RequestHeader("Idempotency-Key") String key,
                                            @Valid @RequestBody CreatePaymentRequest request, Authentication auth) {
        PaymentService.PaymentView payment = payments.create(key, request.sourceAccountId, request.destinationAccountId,
                request.amount, request.currency, auth.getName());
        return ResponseEntity.accepted().location(URI.create("/api/v1/payments/" + payment.id())).body(response(payment));
    }

    @GetMapping List<PaymentService.PaymentView> list() { return payments.list(); }
    @GetMapping("/{id}") PaymentService.PaymentView get(@PathVariable UUID id) { return payments.get(id); }
    @GetMapping("/{id}/timeline") List<PaymentService.TimelineView> timeline(@PathVariable UUID id) { return payments.timeline(id); }
    @GetMapping("/{id}/ledger") List<PaymentService.LedgerView> ledger(@PathVariable UUID id) { return payments.ledger(id); }

    @PostMapping("/{id}/reversals")
    ResponseEntity<PaymentResponse> reverse(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String key, Authentication auth) {
        return ResponseEntity.accepted().body(response(payments.reverse(id, key, auth.getName())));
    }

    private PaymentResponse response(PaymentService.PaymentView p) {
        return new PaymentResponse(p, Map.of("status", "/api/v1/payments/" + p.id(), "ledger", "/api/v1/payments/" + p.id() + "/ledger"));
    }

    record CreatePaymentRequest(@NotNull UUID sourceAccountId, @NotNull UUID destinationAccountId,
                                @NotNull @DecimalMin(value = "0.01") @Digits(integer = 17, fraction = 2) BigDecimal amount,
                                @NotBlank @Pattern(regexp = "INR") String currency) {}
    record PaymentResponse(PaymentService.PaymentView payment, Map<String, String> links) {}
}

