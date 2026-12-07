package com.payflow.rail;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
class RailKafkaConfig {
    @Bean org.apache.kafka.clients.admin.NewTopic requestedTopic() {
        return TopicBuilder.name("payflow.payment.requested").partitions(3).replicas(1).build();
    }
    @Bean org.apache.kafka.clients.admin.NewTopic resultTopic() {
        return TopicBuilder.name("payflow.rail.payment.result").partitions(3).replicas(1).build();
    }
    @Bean org.apache.kafka.clients.admin.NewTopic requestParkingLot() {
        return TopicBuilder.name("payflow.payment.requested.parking-lot").partitions(1).replicas(1).build();
    }
    @Bean CommonErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka) {
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, error) -> new TopicPartition(record.topic() + ".parking-lot", 0));
        return new DefaultErrorHandler(recoverer, new FixedBackOff(500, 3));
    }
}
