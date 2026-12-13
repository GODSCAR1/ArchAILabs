package com.codeja.master_acdc.ordering;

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
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;

/** Utilidad de los IT del orquestador: publica respuestas y lee comandos y DLT por sagaId. */
public final class CheckoutKafka {
  public static final String INVENTORY_COMMANDS = "inventory.checkout-commands";
  public static final String PAYMENTS_COMMANDS = "payments.checkout-commands";
  public static final String BILLING_COMMANDS = "billing.checkout-commands";
  public static final String REPLIES = "ordering.checkout-replies";
  public static final String REPLIES_DLT = "ordering.checkout-replies-dlt";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);
  private static final String AT = "2026-12-05T10:15:30Z";

  private final String bootstrapServers;

  CheckoutKafka(String bootstrapServers) {
    this.bootstrapServers = bootstrapServers;
  }

  public RecordMetadata sendReply(String json, String key) {
    return send(REPLIES, key, json);
  }

  public RecordMetadata sendReply(String json, String key, String traceparent) {
    return send(REPLIES, key, json, traceparent);
  }

  /** Publica un mensaje contractual en un topic de participantes. */
  public RecordMetadata send(String topic, String key, String json) {
    try (KafkaProducer<String, String> producer = new KafkaProducer<>(producerProperties())) {
      return producer.send(new ProducerRecord<>(topic, key, json)).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while sending a checkout message", interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Could not send a checkout message", failure);
    }
  }

  public RecordMetadata send(String topic, String key, String json, String traceparent) {
    ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, json);
    record
        .headers()
        .add("traceparent", traceparent.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    try (KafkaProducer<String, String> producer = new KafkaProducer<>(producerProperties())) {
      return producer.send(record).get();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while sending a checkout message", interrupted);
    } catch (java.util.concurrent.ExecutionException failure) {
      throw new IllegalStateException("Could not send a checkout message", failure);
    }
  }

  public List<String> commands(String topic, UUID sagaId, int expected) {
    return values(topic, sagaId.toString(), expected);
  }

  public List<String> deadLetters(UUID sagaId, int expected) {
    return values(REPLIES_DLT, sagaId.toString(), expected);
  }

  public List<String> values(String topic, String key, int expected) {
    return records(topic, key, expected).stream().map(ConsumerRecord::value).toList();
  }

  public List<ConsumerRecord<String, String>> records(String topic, String key, int expected) {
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

  public boolean noRecords(String topic, String key, Duration window) {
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
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, "checkout-it-" + UUID.randomUUID());
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
    return properties;
  }

  public static String stockReserved(UUID sagaId) {
    return envelope(UUID.randomUUID(), "StockReserved", sagaId, "{}");
  }

  static String stockRejected(UUID sagaId, String reason) {
    return envelope(UUID.randomUUID(), "StockRejected", sagaId, "{\"reason\":\"" + reason + "\"}");
  }

  static String paymentCaptured(UUID sagaId) {
    return envelope(UUID.randomUUID(), "PaymentCaptured", sagaId, "{}");
  }

  static String paymentDeclined(UUID sagaId) {
    return envelope(UUID.randomUUID(), "PaymentDeclined", sagaId, "{}");
  }

  static String paymentRefunded(UUID sagaId) {
    return envelope(UUID.randomUUID(), "PaymentRefunded", sagaId, "{}");
  }

  static String stockReleased(UUID sagaId) {
    return envelope(UUID.randomUUID(), "StockReleased", sagaId, "{}");
  }

  static String invoiceIssued(UUID sagaId) {
    return envelope(
        UUID.randomUUID(),
        "InvoiceIssued",
        sagaId,
        "{\"invoiceId\":\"" + sagaId + "\",\"issuedAt\":\"" + AT + "\"}");
  }

  static String captureCommand(UUID sagaId, UUID orderId, String total) {
    return """
    {"eventId":"%s","type":"CapturePayment","version":1,"occurredAt":"%s","sagaId":"%s",
     "orderId":"%s","payload":{"total":%s,"currency":"COP"}}
    """
        .formatted(UUID.randomUUID(), AT, sagaId, orderId, total);
  }

  static String refundCommand(UUID sagaId, UUID orderId) {
    return """
    {"eventId":"%s","type":"RefundPayment","version":1,"occurredAt":"%s","sagaId":"%s",
     "orderId":"%s","payload":{}}
    """
        .formatted(UUID.randomUUID(), AT, sagaId, orderId);
  }

  private static String envelope(UUID eventId, String type, UUID sagaId, String payload) {
    return """
    {"eventId":"%s","type":"%s","version":1,"occurredAt":"%s","sagaId":"%s","payload":%s}
    """
        .formatted(eventId, type, AT, sagaId, payload);
  }
}
