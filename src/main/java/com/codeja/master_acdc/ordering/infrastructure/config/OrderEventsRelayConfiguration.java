package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OutboxKafkaRelay;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.ScheduledOrderEventsRelay;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
public class OrderEventsRelayConfiguration {
  @Bean
  @org.springframework.context.annotation.Primary
  public ProducerFactory<Object, Object> orderEventsProducerFactory(
      KafkaProperties kafkaProperties, KafkaConnectionDetails connectionDetails) {
    Map<String, Object> config = new HashMap<>(kafkaProperties.buildProducerProperties());
    config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    return new DefaultKafkaProducerFactory<>(config);
  }

  @Bean
  public OutboxKafkaRelay outboxKafkaRelay(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,
      @org.springframework.beans.factory.annotation.Qualifier("orderEventsProducerFactory") ProducerFactory<Object, Object> producerFactory,
      TraceContext trace) {
    return new OutboxKafkaRelay(
        jdbc,
        new TransactionTemplate(manager),
        producerFactory,
        OrderEventsKafkaConfiguration.ORDER_EVENTS_TOPIC,
        trace);
  }

  @Bean
  public ScheduledOrderEventsRelay scheduledOrderEventsRelay(OutboxKafkaRelay relay) {
    return new ScheduledOrderEventsRelay(relay::publishPending);
  }
}
