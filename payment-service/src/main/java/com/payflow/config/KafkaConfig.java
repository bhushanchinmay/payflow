package com.payflow.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import org.apache.kafka.common.TopicPartition;

@Configuration
@ConditionalOnProperty(name = "payflow.kafka.topics-enabled", havingValue = "true", matchIfMissing = true)
class KafkaConfig {
    @Bean NewTopic paymentRequested() { return TopicBuilder.name("payflow.payment.requested").partitions(3).replicas(1).build(); }
    @Bean NewTopic railResult() { return TopicBuilder.name("payflow.rail.payment.result").partitions(3).replicas(1).build(); }
    @Bean NewTopic paymentEvents() { return TopicBuilder.name("payflow.payment.events").partitions(3).replicas(1).build(); }
    @Bean NewTopic paymentParkingLot() { return TopicBuilder.name("payflow.payment.events.parking-lot").partitions(1).replicas(1).build(); }
    @Bean NewTopic requestParkingLot() { return TopicBuilder.name("payflow.payment.requested.parking-lot").partitions(1).replicas(1).build(); }
    @Bean NewTopic resultParkingLot() { return TopicBuilder.name("payflow.rail.payment.result.parking-lot").partitions(1).replicas(1).build(); }
    @Bean CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka) {
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, error) -> new TopicPartition(record.topic() + ".parking-lot", 0));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(500, 3));
    }
}
