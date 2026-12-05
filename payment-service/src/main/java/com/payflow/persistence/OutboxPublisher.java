package com.payflow.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.micrometer.core.instrument.Gauge;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Component
public class OutboxPublisher {
    private final OutboxEventRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final AuditRecordRepository audits;
    private final int maxAttempts;

    public OutboxPublisher(OutboxEventRepository outbox, KafkaTemplate<String, String> kafka, ObjectMapper json, AuditRecordRepository audits,
                           io.micrometer.core.instrument.MeterRegistry metrics,
                           @Value("${payflow.outbox.max-attempts:5}") int maxAttempts) {
        this.outbox = outbox; this.kafka = kafka; this.json = json; this.audits = audits; this.maxAttempts = maxAttempts;
        Gauge.builder("payflow.outbox.backlog", outbox, OutboxEventRepository::countByPublishedAtIsNull).register(metrics);
    }

    @Scheduled(fixedDelayString = "${payflow.outbox.interval-ms:1000}", initialDelayString = "${payflow.outbox.initial-delay-ms:1000}")
    @Transactional
    public void publishPending() {
        for (OutboxEventEntity event : outbox.findTop100ByPublishedAtIsNullOrderByOccurredAt()) {
            try {
                String topic = event.attempts >= maxAttempts ? event.topic + ".parking-lot" : event.topic;
                ObjectNode envelope = json.createObjectNode();
                envelope.put("eventId", event.id.toString());
                envelope.put("eventType", event.eventType);
                envelope.put("eventVersion", event.eventVersion);
                envelope.put("aggregateId", event.aggregateId.toString());
                envelope.put("occurredAt", event.occurredAt.toString());
                envelope.put("correlationId", event.correlationId);
                envelope.set("payload", json.readTree(event.payload));
                kafka.send(topic, event.aggregateId.toString(), json.writeValueAsString(envelope)).get();
                event.published(Instant.now());
            } catch (Exception failure) {
                event.failed(failure);
            }
        }
    }

    @Transactional
    public void replay(java.util.UUID id, String operator) {
        OutboxEventEntity event = outbox.findById(id).orElseThrow(() -> new java.util.NoSuchElementException("Outbox event not found: " + id));
        event.replay();
        audits.save(new AuditRecordEntity("PARKING_LOT_EVENT_REPLAYED", "OUTBOX_EVENT", id.toString(), operator,
                "Event returned to the outbox", Instant.now()));
    }
}
