package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.KafkaConsumerFailureHandling;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OrderEventsDeadLetters;
import io.micrometer.observation.ObservationRegistry;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.listener.DefaultErrorHandler;

/**
 * Lab S24 paso 9 (zona protegida): errores de los consumidores de proyección, con la política común
 * de docs/events.md (bound-unexpected-kafka-consumer-retries). Veneno al DLT sin reintentos;
 * infraestructura (por ejemplo, Mongo caído) sin límite y nunca al DLT; inesperada, tres reintentos
 * (100/200/400 ms) y al DLT. El offset no avanza hasta que el DLT confirma. El DLT lo declara
 * también catalog-service con la misma configuración.
 */
@Configuration
public class OrderProjectionsConsumerConfiguration {
  static final String ORDER_EVENTS_DLT = OrderEventsKafkaConfiguration.ORDER_EVENTS_TOPIC + "-dlt";
  private static final int DLT_PARTITIONS = 6;

  @Bean
  NewTopic orderEventsDlt() {
    return TopicBuilder.name(ORDER_EVENTS_DLT).partitions(DLT_PARTITIONS).replicas(1).build();
  }

  @Bean
  DefaultErrorHandler orderProjectionsErrorHandler(
      KafkaConnectionDetails connectionDetails, ObservationRegistry observations) {
    return KafkaConsumerFailureHandling.errorHandler(
        OrderEventsDeadLetters.recoverer(connectionDetails.getBootstrapServers(), observations));
  }
}
