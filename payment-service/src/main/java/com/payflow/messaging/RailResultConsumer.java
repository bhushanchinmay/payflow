package com.payflow.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.payflow.persistence.PaymentService;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class RailResultConsumer {
    private final ObjectMapper json;
    private final PaymentService payments;
    private final MeterRegistry metrics;

    public RailResultConsumer(ObjectMapper json, PaymentService payments, MeterRegistry metrics) {
        this.json = json; this.payments = payments; this.metrics = metrics;
    }

    @KafkaListener(topics = "payflow.rail.payment.result")
    public void consume(String raw) throws Exception {
        try {
            EventEnvelope event = json.readValue(raw, EventEnvelope.class);
            payments.applyRailResult(event.eventId(), event.aggregateId(), event.payload().path("result").asText(), event.correlationId());
        } catch (Exception error) {
            metrics.counter("payflow.consumer.failures", "consumer", "rail-result").increment();
            throw error;
        }
    }
}

