package com.payflow.messaging;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

public record EventEnvelope(UUID eventId, String eventType, int eventVersion, UUID aggregateId,
                            Instant occurredAt, String correlationId, JsonNode payload) {}

