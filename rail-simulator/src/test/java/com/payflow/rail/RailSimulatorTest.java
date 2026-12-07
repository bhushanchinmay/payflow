package com.payflow.rail;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.kafka.core.KafkaTemplate;
import org.mockito.ArgumentCaptor;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class RailSimulatorTest {
    @TempDir
    Path outcomeDirectory;
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final String raw = "{\"aggregateId\":\"" + UUID.randomUUID() + "\",\"correlationId\":\"test\"}";

    @Test
    void sendFailureReachesListener() {
        RailSimulator rail = new RailSimulator(new ObjectMapper(), kafka, outcomeDirectory.toString());
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")));

        assertThrows(Exception.class, () -> rail.paymentRequested(raw));
    }

    @Test
    void redeliveryKeepsTheOriginalOutcome() throws Exception {
        RailSimulator rail = new RailSimulator(new ObjectMapper(), kafka, outcomeDirectory.toString());
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        rail.next("REJECTED");

        rail.paymentRequested(raw);
        RailSimulator restartedRail = new RailSimulator(new ObjectMapper(), kafka, outcomeDirectory.toString());
        restartedRail.paymentRequested(raw);

        ArgumentCaptor<String> messages = ArgumentCaptor.forClass(String.class);
        verify(kafka, times(2)).send(anyString(), anyString(), messages.capture());
        assertEquals(new ObjectMapper().readTree(messages.getAllValues().get(0)).path("payload").path("result").asText(),
                new ObjectMapper().readTree(messages.getAllValues().get(1)).path("payload").path("result").asText());
    }

    @Test
    void failedPersistenceKeepsTheSelectedOutcomeForRetry() throws Exception {
        RailSimulator rail = new RailSimulator(new ObjectMapper(), kafka, outcomeDirectory.toString());
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        rail.next("REJECTED");
        Set<PosixFilePermission> writable = Files.getPosixFilePermissions(outcomeDirectory);
        try {
            Files.setPosixFilePermissions(outcomeDirectory, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_EXECUTE));
            assertThrows(Exception.class, () -> rail.paymentRequested(raw));
        } finally {
            Files.setPosixFilePermissions(outcomeDirectory, writable);
        }

        rail.paymentRequested(raw);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(anyString(), anyString(), message.capture());
        assertEquals("REJECTED", new ObjectMapper().readTree(message.getValue()).path("payload").path("result").asText());
    }
}
