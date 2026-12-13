package com.codeja.master_acdc.inventory.infrastructure.config;

import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryStockKafkaRelay;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.ScheduledInventoryStockRelay;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Topic y productor del saldo de Inventario. El envío vive en el adaptador de mensajería; aquí solo
 * se declara el topic compactado y se construye el productor (ADR 0020).
 */
@Configuration
public class InventoryStockKafkaConfiguration {
  static final String STOCK_LEVELS_TOPIC = "inventory.stock-levels";
  static final int STOCK_LEVELS_PARTITIONS = 6;

  @Bean
  NewTopic inventoryStockLevelsTopic() {
    return TopicBuilder.name(STOCK_LEVELS_TOPIC)
        .partitions(STOCK_LEVELS_PARTITIONS)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, "-1")
        .config(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_COMPACT)
        .build();
  }

  @Bean
  public ProducerFactory<Object, Object> inventoryStockProducerFactory(
      KafkaProperties kafkaProperties, KafkaConnectionDetails connectionDetails) {
    Map<String, Object> config = new HashMap<>(kafkaProperties.buildProducerProperties());
    config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    return new DefaultKafkaProducerFactory<>(config);
  }

  @Bean
  public InventoryStockKafkaRelay inventoryStockKafkaRelay(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,
      @Qualifier("inventoryStockProducerFactory") ProducerFactory<Object, Object> producerFactory,
      TraceContext trace) {
    return new InventoryStockKafkaRelay(
        jdbc, new TransactionTemplate(manager), producerFactory, STOCK_LEVELS_TOPIC, trace);
  }

  @Bean
  public ScheduledInventoryStockRelay scheduledInventoryStockRelay(InventoryStockKafkaRelay relay) {
    return new ScheduledInventoryStockRelay(relay::publishPending);
  }
}
