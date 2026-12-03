package com.codeja.master_acdc.catalog.infrastructure.config;

import com.codeja.master_acdc.catalog.application.port.ProjectOrderEvent;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.OrderEventMessage;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.OrderEventRejectedException;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.OrderEventsListener;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Consumidor de eventos de Pedidos: topic de fallos, reintentos y listener. Los fallos permanentes
 * del contrato no se reintentan; los transitorios sí y, si persisten, van al topic de fallos.
 */
@Configuration
public class OrderEventsConsumerConfiguration {
  static final String ORDER_EVENTS_DLT = "ordering.order-events-dlt";
  private static final int DLT_PARTITIONS = 6;
  private static final long RETRIES = 2L;

  @Bean
  NewTopic orderEventsDlt() {
    return TopicBuilder.name(ORDER_EVENTS_DLT).partitions(DLT_PARTITIONS).replicas(1).build();
  }

  @Bean
  DefaultErrorHandler orderEventsErrorHandler(KafkaConnectionDetails connectionDetails) {
    DeadLetterPublishingRecoverer recoverer =
        new DeadLetterPublishingRecoverer(deadLetterTemplate(connectionDetails));
    DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(0L, RETRIES));
    handler.addNotRetryableExceptions(OrderEventRejectedException.class);
    return handler;
  }

  @Bean
  OrderEventsListener orderEventsListener(ProjectOrderEvent projectOrderEvent) {
    return new OrderEventsListener(projectOrderEvent);
  }

  private KafkaTemplate<Object, Object> deadLetterTemplate(
      KafkaConnectionDetails connectionDetails) {
    Map<Class<?>, Serializer<?>> keySerializers = new HashMap<>();
    keySerializers.put(String.class, new StringSerializer());
    Map<Class<?>, Serializer<?>> valueSerializers = new HashMap<>();
    valueSerializers.put(byte[].class, new ByteArraySerializer());
    valueSerializers.put(OrderEventMessage.class, new JacksonJsonSerializer<>());
    Map<String, Object> producerProperties = new HashMap<>();
    producerProperties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", connectionDetails.getBootstrapServers()));
    DefaultKafkaProducerFactory<Object, Object> factory =
        new DefaultKafkaProducerFactory<>(
            producerProperties,
            new DelegatingByTypeSerializer(keySerializers),
            new DelegatingByTypeSerializer(valueSerializers));
    return new KafkaTemplate<>(factory);
  }
}
