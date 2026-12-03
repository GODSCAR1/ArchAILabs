package com.codeja.master_acdc.ordering.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.ScheduledOrderEventsRelay;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Properties;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.scheduling.annotation.Scheduled;

class OrderEventsRelayConfigurationTest {

  @Test
  void should_build_producer_factory_when_inspecting_configuration() {
    KafkaProperties properties = new KafkaProperties();
    properties.setBootstrapServers(List.of("localhost:9092"));
    properties.getProducer().setAcks("all");
    properties.getProducer().getProperties().put("enable.idempotence", "true");
    properties.getProducer().getProperties().put("spring.json.add.type.headers", "false");

    var factory =
        new OrderEventsRelayConfiguration()
            .orderEventsProducerFactory(properties, () -> List.of("localhost:9092"));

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
        ScheduledOrderEventsRelay.class.getMethod("relay").getAnnotation(Scheduled.class);
    assertThat(scheduled.initialDelayString()).contains("shop.order-events-relay.initial-delay");
    assertThat(scheduled.fixedDelayString()).contains("shop.order-events-relay.poll-delay");
  }

  @Test
  void should_disable_scheduler_when_test_properties_are_loaded() {
    Properties properties = testProperties();
    assertThat(properties)
        .containsEntry("shop.order-events-relay.initial-delay", "PT1H")
        .containsEntry("shop.order-events-relay.poll-delay", "PT1H");
  }

  private static Properties testProperties() {
    Properties properties = new Properties();
    try (InputStream input =
        OrderEventsRelayConfigurationTest.class.getResourceAsStream(
            "/application-test.properties")) {
      properties.load(input);
      return properties;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
