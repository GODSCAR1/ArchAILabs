package com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

/**
 * Publicación al DLT {@code <topic>-dlt} del consumidor de Pagos, en la misma partición. Vive en el
 * adaptador de salida porque necesita un KafkaTemplate; si el DLT no confirma, el recoverer falla y
 * el offset no avanza.
 */
public final class PaymentCheckoutDeadLetters {
  private static final Duration SEND_TIMEOUT = Duration.ofSeconds(10);

  private PaymentCheckoutDeadLetters() {}

  public static DeadLetterPublishingRecoverer recoverer(
      List<String> bootstrapServers, ObservationRegistry observations) {
    return recoverer(template(bootstrapServers, observations));
  }

  static DeadLetterPublishingRecoverer recoverer(KafkaOperations<Object, Object> operations) {
    DeadLetterPublishingRecoverer recoverer =
        new DeadLetterPublishingRecoverer(
            operations,
            (record, failure) -> new TopicPartition(record.topic() + "-dlt", record.partition()));
    recoverer.setWaitForSendResultTimeout(SEND_TIMEOUT);
    // Sin confirmación del DLT el registro no se da por recuperado y el offset no avanza.
    recoverer.setFailIfSendResultIsError(true);
    return recoverer;
  }

  private static KafkaTemplate<Object, Object> template(
      List<String> bootstrapServers, ObservationRegistry observations) {
    Map<Class<?>, Serializer<?>> keySerializers = new HashMap<>();
    keySerializers.put(String.class, new StringSerializer());
    // Bytes ilegibles tal cual; un mensaje ya deserializado, como JSON. Coincidencia por
    // asignación: byte[] antes que Object.
    Map<Class<?>, Serializer<?>> valueSerializers = new LinkedHashMap<>();
    valueSerializers.put(byte[].class, new ByteArraySerializer());
    valueSerializers.put(Object.class, new JacksonJsonSerializer<>());
    Map<String, Object> properties = new HashMap<>();
    properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", bootstrapServers));
    properties.put(ProducerConfig.ACKS_CONFIG, "all");
    properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 5000);
    properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 2000);
    properties.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5000);
    DefaultKafkaProducerFactory<Object, Object> factory =
        new DefaultKafkaProducerFactory<>(
            properties,
            new DelegatingByTypeSerializer(keySerializers),
            new DelegatingByTypeSerializer(valueSerializers, true));
    KafkaTemplate<Object, Object> template = new KafkaTemplate<>(factory);
    template.setObservationRegistry(observations);
    template.setObservationEnabled(true);
    return template;
  }
}
