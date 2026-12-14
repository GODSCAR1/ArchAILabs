package com.codeja.master_acdc.catalog.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;

class KafkaTracingConfigurationTest {
  @Test
  @DisplayName("La fábrica manual de stock usa el registro de observaciones real")
  void should_enable_observation_when_stock_factory_is_built() {
    ObservationRegistry observations = ObservationRegistry.create();
    KafkaProperties properties = new KafkaProperties();
    properties.setBootstrapServers(List.of("localhost:9092"));

    var factory =
        new StockLevelEventsConsumerConfiguration()
            .stockLevelEventsContainerFactory(
                properties,
                () -> List.of("localhost:9092"),
                mock(DefaultErrorHandler.class),
                observations,
                new SimpleMeterRegistry());

    assertThat(factory.getContainerProperties().getObservationRegistry()).isSameAs(observations);
    assertThat(factory.getContainerProperties().isObservationEnabled()).isTrue();
  }
}
