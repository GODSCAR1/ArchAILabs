package com.codeja.master_acdc.inventory.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Properties;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.scheduling.annotation.Scheduled;

class InventoryStockKafkaConfigurationTest {

  @Test
  void should_declare_compact_topic_when_inspecting_configuration() {
    var topic = new InventoryStockKafkaConfiguration().inventoryStockLevelsTopic();

    assertThat(topic.name()).isEqualTo("inventory.stock-levels");
    assertThat(topic.numPartitions()).isEqualTo(6);
    assertThat(topic.replicationFactor()).isEqualTo((short) 1);
    assertThat(topic.configs())
        .containsEntry(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_COMPACT)
        .containsEntry(TopicConfig.RETENTION_MS_CONFIG, "-1")
        .containsEntry(TopicConfig.RETENTION_BYTES_CONFIG, "-1");
  }

  @Test
  void should_build_producer_factory_when_inspecting_configuration() {
    KafkaProperties properties = new KafkaProperties();
    properties.setBootstrapServers(List.of("localhost:9092"));
    properties.getProducer().setAcks("all");
    properties.getProducer().getProperties().put("enable.idempotence", "true");
    properties.getProducer().getProperties().put("spring.json.add.type.headers", "false");

    var factory =
        new InventoryStockKafkaConfiguration()
            .inventoryStockProducerFactory(properties, () -> List.of("localhost:9092"));

    assertThat(factory.getConfigurationProperties())
        .containsEntry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, List.of("localhost:9092"))
        .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
        .containsEntry(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class)
        .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class)
        .containsEntry("enable.idempotence", "true")
        .containsEntry("spring.json.add.type.headers", "false");
  }

  @Test
  void should_schedule_with_configurable_delays_when_inspecting_scheduler() throws Exception {
    Scheduled scheduled =
        com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging
            .ScheduledInventoryStockRelay.class
            .getMethod("relay")
            .getAnnotation(Scheduled.class);

    assertThat(scheduled.initialDelayString()).contains("shop.inventory-stock-relay.initial-delay");
    assertThat(scheduled.fixedDelayString()).contains("shop.inventory-stock-relay.poll-delay");
  }

  @Test
  void should_disable_scheduler_when_test_properties_are_loaded() throws Exception {
    Properties properties = new Properties();
    try (var input = getClass().getResourceAsStream("/application-test.properties")) {
      properties.load(input);
    }
    assertThat(properties)
        .containsEntry("shop.inventory-stock-relay.initial-delay", "PT1H")
        .containsEntry("shop.inventory-stock-relay.poll-delay", "PT1H");
  }
}
