package com.codeja.master_acdc.payments.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging.KafkaConsumerFailureHandling;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;

class KafkaTracingConfigurationTest {
  @Test
  @DisplayName("La fábrica manual de comandos usa el registro de observaciones real")
  void should_enable_observation_when_checkout_factory_is_built() {
    ObservationRegistry observations = ObservationRegistry.create();
    KafkaProperties properties = new KafkaProperties();
    properties.setBootstrapServers(List.of("localhost:9092"));

    try (var handling = new KafkaConsumerFailureHandling()) {
      var factory =
          new PaymentCheckoutKafkaConfiguration()
              .paymentsCheckoutContainerFactory(
                  properties,
                  () -> List.of("localhost:9092"),
                  new PaymentCheckoutKafkaConfiguration()
                      .paymentsCheckoutErrorHandler(
                          handling, () -> List.of("localhost:9092"), observations),
                  handling,
                  new PaymentCheckoutKafkaConfiguration.KafkaTelemetry(
                      observations, new SimpleMeterRegistry()));

      assertThat(factory.getContainerProperties().getObservationRegistry()).isSameAs(observations);
      assertThat(factory.getContainerProperties().isObservationEnabled()).isTrue();
    }
  }
}
