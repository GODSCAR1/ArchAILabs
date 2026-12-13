package com.codeja.master_acdc.catalog.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.StockLevelEventMessage;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.StockLevelEventsListener;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;

class StockLevelConsumerConfigurationTest {

  @Test
  void should_use_own_group_and_message_type_when_inspecting_stock_factory() {
    KafkaProperties properties = new KafkaProperties();
    properties.setBootstrapServers(List.of("localhost:9092"));

    var factory =
        new StockLevelEventsConsumerConfiguration()
            .stockLevelEventsContainerFactory(
                properties,
                () -> List.of("localhost:9092"),
                mock(DefaultErrorHandler.class),
                ObservationRegistry.NOOP,
                new SimpleMeterRegistry());

    assertThat(factory.getConsumerFactory().getConfigurationProperties())
        .containsEntry(ConsumerConfig.GROUP_ID_CONFIG, "catalog-service-stock")
        .containsEntry(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
        .containsEntry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
        .containsEntry(
            ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class)
        .containsEntry(
            ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS, JacksonJsonDeserializer.class)
        .containsEntry(
            JacksonJsonDeserializer.VALUE_DEFAULT_TYPE, StockLevelEventMessage.class.getName())
        .containsEntry(JacksonJsonDeserializer.USE_TYPE_INFO_HEADERS, false);
    assertThat(factory.getContainerProperties().getObservationRegistry())
        .isSameAs(ObservationRegistry.NOOP);
    assertThat(factory.getContainerProperties().isObservationEnabled()).isTrue();
  }

  @Test
  void should_declare_stock_listener_with_own_factory_when_inspecting_annotation()
      throws Exception {
    var listener =
        StockLevelEventsListener.class.getDeclaredMethod(
            "onStockLevelEvent", org.apache.kafka.clients.consumer.ConsumerRecord.class);
    var annotation =
        listener.getAnnotation(org.springframework.kafka.annotation.KafkaListener.class);

    assertThat(annotation.topics()).containsExactly("inventory.stock-levels");
    assertThat(annotation.groupId()).isEqualTo("catalog-service-stock");
    assertThat(annotation.containerFactory()).isEqualTo("stockLevelEventsContainerFactory");
  }
}
