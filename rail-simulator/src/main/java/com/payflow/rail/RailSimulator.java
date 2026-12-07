package com.payflow.rail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/demo")
public class RailSimulator {
    private static final Set<String> RESULTS = Set.of("SUCCESS", "REJECTED", "TIMEOUT");
    private String nextResult = "SUCCESS";
    // This assumes one simulator writer. Use a shared database if replicas are needed.
    private final Path outcomeDirectory;
    private final ObjectMapper json;
    private final KafkaTemplate<String, String> kafka;

    public RailSimulator(ObjectMapper json, KafkaTemplate<String, String> kafka,
                         @Value("${payflow.rail.outcome-dir:./data/rail-outcomes}") String outcomeDirectory) {
        this.json = json;
        this.kafka = kafka;
        this.outcomeDirectory = Path.of(outcomeDirectory);
    }

    @PostMapping("/next-result/{result}")
    public synchronized Map<String, String> next(@PathVariable String result) {
        String normalized = result.toUpperCase();
        if (!RESULTS.contains(normalized)) throw new IllegalArgumentException("Result must be SUCCESS, REJECTED, or TIMEOUT");
        nextResult = normalized;
        return Map.of("nextResult", normalized);
    }

    @KafkaListener(topics = "payflow.payment.requested")
    public void paymentRequested(String raw) throws Exception {
        JsonNode request = json.readTree(raw);
        UUID paymentId = UUID.fromString(request.path("aggregateId").asText());
        String result = outcomeFor(paymentId);
        ObjectNode envelope = json.createObjectNode();
        envelope.put("eventId", UUID.randomUUID().toString());
        envelope.put("eventType", "rail.payment.result.v1");
        envelope.put("eventVersion", 1);
        envelope.put("aggregateId", paymentId.toString());
        envelope.put("occurredAt", Instant.now().toString());
        envelope.put("correlationId", request.path("correlationId").asText());
        envelope.set("payload", json.valueToTree(Map.of("result", result)));
        kafka.send("payflow.rail.payment.result", paymentId.toString(), json.writeValueAsString(envelope)).get();
    }

    private synchronized String outcomeFor(UUID paymentId) throws IOException {
        Files.createDirectories(outcomeDirectory);
        Path outcomeFile = outcomeDirectory.resolve(paymentId + ".result");
        if (Files.exists(outcomeFile)) return readOutcome(outcomeFile);

        String result = nextResult;
        Path temporary = Files.createTempFile(outcomeDirectory, paymentId + ".", ".tmp");
        try {
            Files.writeString(temporary, result, StandardCharsets.UTF_8);
            Files.move(temporary, outcomeFile, StandardCopyOption.ATOMIC_MOVE);
            nextResult = "SUCCESS";
        } finally {
            Files.deleteIfExists(temporary);
        }
        return result;
    }

    private String readOutcome(Path outcomeFile) throws IOException {
        String result = Files.readString(outcomeFile, StandardCharsets.UTF_8).trim();
        if (!RESULTS.contains(result)) throw new IllegalStateException("Invalid stored rail outcome");
        return result;
    }
}
