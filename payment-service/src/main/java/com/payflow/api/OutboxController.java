package com.payflow.api;

import com.payflow.persistence.OutboxPublisher;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/outbox")
class OutboxController {
    private final OutboxPublisher outbox;
    OutboxController(OutboxPublisher outbox) { this.outbox = outbox; }
    @PostMapping("/{id}/replay") ResponseEntity<Void> replay(@PathVariable UUID id, Authentication auth) {
        outbox.replay(id, auth.getName());
        return ResponseEntity.accepted().build();
    }
}
