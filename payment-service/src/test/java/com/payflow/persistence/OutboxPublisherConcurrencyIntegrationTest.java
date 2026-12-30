package com.payflow.persistence;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.kafka.admin.fail-fast=false",
        "payflow.kafka.topics-enabled=false",
        "payflow.outbox.initial-delay-ms=3600000"
})
class OutboxPublisherConcurrencyIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired OutboxPublisher publisher;
    @Autowired OutboxEventRepository outbox;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoBean KafkaTemplate<String, String> kafka;

    @Test
    void concurrentPublishersSendEachEventOnceWithoutWaiting() throws Exception {
        OutboxEventEntity first = pendingEvent();
        List<String> sentKeys = new CopyOnWriteArrayList<>();
        CountDownLatch firstIsSending = new CountDownLatch(1);
        CountDownLatch firstMayFinish = new CountDownLatch(1);
        when(kafka.send(anyString(), anyString(), anyString())).thenAnswer(call -> {
            sentKeys.add(call.getArgument(1));
            if (sentKeys.size() == 1) {
                firstIsSending.countDown();
                firstMayFinish.await(20, TimeUnit.SECONDS);
            }
            return CompletableFuture.completedFuture(null);
        });

        OutboxEventEntity second;
        try (var executor = Executors.newFixedThreadPool(2)) {
            try {
                var publisherA = executor.submit(publisher::publishPending);
                assertTrue(firstIsSending.await(10, TimeUnit.SECONDS));

                second = pendingEvent();
                executor.submit(publisher::publishPending).get(5, TimeUnit.SECONDS);

                firstMayFinish.countDown();
                publisherA.get(10, TimeUnit.SECONDS);
            } finally {
                firstMayFinish.countDown();
            }
        }

        assertEquals(List.of(first.aggregateId.toString(), second.aggregateId.toString()), sentKeys);
        assertNotNull(outbox.findById(first.id).orElseThrow().publishedAt);
        assertNotNull(outbox.findById(second.id).orElseThrow().publishedAt);
    }

    @Test
    void crashBeforeCommitSendsTheSameEventAgain() {
        OutboxEventEntity event = pendingEvent();
        List<String> messages = new CopyOnWriteArrayList<>();
        when(kafka.send(anyString(), anyString(), anyString())).thenAnswer(call -> {
            messages.add(call.getArgument(2));
            return CompletableFuture.completedFuture(null);
        });

        // Rolling back after the send leaves the same database state as a crash before the commit.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            publisher.publishPending();
            status.setRollbackOnly();
        });
        assertNull(outbox.findById(event.id).orElseThrow().publishedAt);

        publisher.publishPending();

        assertEquals(2, messages.size());
        assertEquals(messages.get(0), messages.get(1));
        assertTrue(messages.get(0).contains(event.id.toString()));
        assertNotNull(outbox.findById(event.id).orElseThrow().publishedAt);
    }

    private OutboxEventEntity pendingEvent() {
        return outbox.save(new OutboxEventEntity(UUID.randomUUID(), "payment.requested.v1", UUID.randomUUID(),
                Instant.now(), "test", "{}", "payflow.payment.requested"));
    }
}
