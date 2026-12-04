package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OrderEventsDeadLetters;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

/**
 * Lab S24 paso 9 (zona protegida): errores de los consumidores de proyección. Veneno (mensaje
 * ilegible o rechazado por el mapper) al DLT sin reintentos; cualquier otro fallo (por ejemplo,
 * Mongo caído) se reintenta sin límite y nunca va al DLT: mientras el almacén no responde, bloquear
 * la partición conserva el evento. El DLT lo declara también catalog-service con la misma
 * configuración.
 */
@Configuration
public class OrderProjectionsConsumerConfiguration {
  static final String ORDER_EVENTS_DLT = OrderEventsKafkaConfiguration.ORDER_EVENTS_TOPIC + "-dlt";
  private static final int DLT_PARTITIONS = 6;
  private static final long INITIAL_INTERVAL_MS = 500L;
  private static final double MULTIPLIER = 2.0;
  private static final long MAX_INTERVAL_MS = 30_000L;

  @Bean
  NewTopic orderEventsDlt() {
    return TopicBuilder.name(ORDER_EVENTS_DLT).partitions(DLT_PARTITIONS).replicas(1).build();
  }

  @Bean
  DefaultErrorHandler orderProjectionsErrorHandler(KafkaConnectionDetails connectionDetails) {
    ExponentialBackOff backOff = new ExponentialBackOff(INITIAL_INTERVAL_MS, MULTIPLIER);
    backOff.setMaxInterval(MAX_INTERVAL_MS);
    backOff.setMaxElapsedTime(Long.MAX_VALUE);
    DefaultErrorHandler handler =
        new DefaultErrorHandler(
            OrderEventsDeadLetters.recoverer(connectionDetails.getBootstrapServers()), backOff);
    // DeserializationException ya es no reintentable por defecto en DefaultErrorHandler.
    handler.addNotRetryableExceptions(OrderProjectionRejectedException.class);
    return handler;
  }
}
