package com.codeja.master_acdc.catalog.infrastructure.config;

import com.codeja.master_acdc.catalog.application.port.ProjectOrderEvent;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.KafkaConsumerFailureHandling;
import com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.OrderEventsListener;
import io.micrometer.observation.ObservationRegistry;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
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

/**
 * Consumidor de eventos de Pedidos y de stock: topic de fallos, reintentos y listener (zona
 * protegida, lab S24 paso 11), con la política común de docs/events.md
 * (bound-unexpected-kafka-consumer-retries). Veneno al topic de fallos sin reintentos;
 * infraestructura (por ejemplo, Mongo caído) sin límite y nunca al topic de fallos; inesperada,
 * tres reintentos (100/200/400 ms) y al topic de fallos. El offset no avanza hasta que el topic de
 * fallos confirma.
 */
@Configuration
public class OrderEventsConsumerConfiguration {
  static final String ORDER_EVENTS_DLT = "ordering.order-events-dlt";
  static final String STOCK_LEVELS_DLT = "inventory.stock-levels-dlt";
  private static final int DLT_PARTITIONS = 6;

  @Bean
  NewTopic orderEventsDlt() {
    return TopicBuilder.name(ORDER_EVENTS_DLT).partitions(DLT_PARTITIONS).replicas(1).build();
  }

  // Lab S24 (ADR 0020): DLT de los eventos de stock, declarado por su consumidor como el de
  // pedidos.
  @Bean
  NewTopic stockLevelsDlt() {
    return TopicBuilder.name(STOCK_LEVELS_DLT).partitions(DLT_PARTITIONS).replicas(1).build();
  }

  @Bean
  DefaultErrorHandler orderEventsErrorHandler(
      KafkaConnectionDetails connectionDetails, ObservationRegistry observations) {
    // Lab S24 (ADR 0020): un DLT por topic de origen (<topic>-dlt, misma partición):
    // ordering.order-events
    // → ordering.order-events-dlt e inventory.stock-levels → inventory.stock-levels-dlt. El mismo
    // manejador
    // sirve a los dos listeners.
    DeadLetterPublishingRecoverer recoverer =
        new DeadLetterPublishingRecoverer(
            deadLetterTemplate(connectionDetails, observations),
            (record, failure) -> new TopicPartition(record.topic() + "-dlt", record.partition()));
    // Sin confirmación del topic de fallos el registro no se da por recuperado.
    recoverer.setFailIfSendResultIsError(true);
    return KafkaConsumerFailureHandling.errorHandler(recoverer);
  }

  @Bean
  OrderEventsListener orderEventsListener(ProjectOrderEvent projectOrderEvent) {
    return new OrderEventsListener(projectOrderEvent);
  }

  private KafkaTemplate<Object, Object> deadLetterTemplate(
      KafkaConnectionDetails connectionDetails, ObservationRegistry observations) {
    Map<Class<?>, Serializer<?>> keySerializers = new HashMap<>();
    keySerializers.put(String.class, new StringSerializer());
    // Bytes ilegibles tal cual; cualquier mensaje ya deserializado (de pedidos o de stock) como
    // JSON. Con
    // coincidencia por asignación el orden importa: byte[] antes que Object.
    Map<Class<?>, Serializer<?>> valueSerializers = new LinkedHashMap<>();
    valueSerializers.put(byte[].class, new ByteArraySerializer());
    valueSerializers.put(Object.class, new JacksonJsonSerializer<>());
    Map<String, Object> producerProperties = new HashMap<>();
    producerProperties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
        String.join(",", connectionDetails.getBootstrapServers()));
    DefaultKafkaProducerFactory<Object, Object> factory =
        new DefaultKafkaProducerFactory<>(
            producerProperties,
            new DelegatingByTypeSerializer(keySerializers),
            new DelegatingByTypeSerializer(valueSerializers, true));
    KafkaTemplate<Object, Object> template = new KafkaTemplate<>(factory);
    // Lab S26: el envío al DLT continúa la traza del registro que falló.
    template.setObservationRegistry(observations);
    template.setObservationEnabled(true);
    return template;
  }
}
