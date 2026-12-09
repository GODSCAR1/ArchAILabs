package com.codeja.master_acdc.inventory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;

/** Utilidad de los IT del participante de Inventario: publica comandos y lee sus topics. */
final class InventoryCheckoutKafka {
  static final String COMMANDS = "inventory.checkout-commands";
  static final String DLT = "inventory.checkout-commands-dlt";
  static final String REPLIES = "ordering.checkout-replies";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  private final String bootstrapServers;

  InventoryCheckoutKafka(String bootstrapServers) {
    this.bootstrapServers = bootstrapServers;
  }

  org.apache.kafka.clients.producer.RecordMetadata send(String key, String json) {
    try (KafkaProducer<String, String> producer = new KafkaProducer<>(producerProperties())) {
      return producer.send(new ProducerRecord<>(COMMANDS, key, json)).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while sending a checkout command", interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Could not send a checkout command", failure);
    }
  }

  List<String> replies(UUID sagaId, int expected) {
    return values(REPLIES, sagaId.toString(), expected);
  }

  List<String> deadLetters(UUID sagaId, int expected) {
    return values(DLT, sagaId.toString(), expected);
  }

  List<String> values(String topic, String key, int expected) {
    return records(topic, key, expected).stream().map(ConsumerRecord::value).toList();
  }

  List<ConsumerRecord<String, String>> records(String topic, String key, int expected) {
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProperties())) {
      consumer.subscribe(List.of(topic));
      Awaitility.await()
          .atMost(TIMEOUT)
          .untilAsserted(
              () -> {
                consumer
                    .poll(Duration.ofMillis(300))
                    .forEach(
                        record -> {
                          if (key.equals(record.key())) {
                            found.add(record);
                          }
                        });
                org.assertj.core.api.Assertions.assertThat(found).hasSize(expected);
              });
    }
    return found;
  }

  boolean noRecords(String topic, String key, Duration window) {
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
    try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProperties())) {
      consumer.subscribe(List.of(topic));
      long deadline = System.nanoTime() + window.toNanos();
      while (System.nanoTime() < deadline) {
        consumer
            .poll(Duration.ofMillis(200))
            .forEach(
                record -> {
                  if (key.equals(record.key())) {
                    found.add(record);
                  }
                });
      }
    }
    return found.isEmpty();
  }

  private Properties producerProperties() {
    Properties properties = new Properties();
    properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.ACKS_CONFIG, "all");
    return properties;
  }

  private Properties consumerProperties() {
    Properties properties = new Properties();
    properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    return properties;
  }

  static String reserveStock(UUID eventId, UUID sagaId, UUID orderId, String linesJson) {
    return """
    {"eventId":"%s","type":"ReserveStock","version":1,"occurredAt":"%s","sagaId":"%s",
     "orderId":"%s","payload":{"lines":[%s]}}
    """
        .formatted(eventId, "2026-12-03T10:15:30Z", sagaId, orderId, linesJson);
  }

  static String releaseStock(UUID eventId, UUID sagaId, UUID orderId) {
    return """
    {"eventId":"%s","type":"ReleaseStock","version":1,"occurredAt":"2026-12-03T10:15:30Z",
     "sagaId":"%s","orderId":"%s","payload":{}}
    """
        .formatted(eventId, sagaId, orderId);
  }

  static String line(UUID productId, int quantity) {
    return """
    {"productId":"%s","quantity":%d}
    """
        .formatted(productId, quantity);
  }

  static String lines(String... lines) {
    return String.join(",", lines);
  }

  static String replyType(String json) {
    return tools.jackson.databind.json.JsonMapper.builder()
        .build()
        .readTree(json)
        .path("type")
        .asText();
  }

  static String replyReason(String json) {
    return tools.jackson.databind.json.JsonMapper.builder()
        .build()
        .readTree(json)
        .path("payload")
        .path("reason")
        .asText();
  }
}
