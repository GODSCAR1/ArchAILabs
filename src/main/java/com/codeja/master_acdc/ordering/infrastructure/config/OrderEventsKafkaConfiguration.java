package com.codeja.master_acdc.ordering.infrastructure.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Declaración del topic de integración de Pedidos; el productor vive en
 * OrderEventsRelayConfiguration.
 */
@Configuration
public class OrderEventsKafkaConfiguration {
  static final String ORDER_EVENTS_TOPIC = "ordering.order-events";
  static final int ORDER_EVENTS_PARTITIONS = 6;

  @Bean
  NewTopic orderEventsTopic() {
    return TopicBuilder.name(ORDER_EVENTS_TOPIC)
        .partitions(ORDER_EVENTS_PARTITIONS)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, "-1")
        .config(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }
}
