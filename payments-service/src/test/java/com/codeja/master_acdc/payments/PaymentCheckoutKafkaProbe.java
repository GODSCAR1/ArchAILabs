package com.codeja.master_acdc.payments;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.kafka.clients.consumer.ConsumerConfig.AUTO_OFFSET_RESET_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.GROUP_ID_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG;
import static org.apache.kafka.clients.consumer.ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG;
import static org.apache.kafka.clients.producer.ProducerConfig.ACKS_CONFIG;
import static org.apache.kafka.clients.producer.ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG;
import static org.apache.kafka.clients.producer.ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;

/**
 * Sonda de los IT: publica comandos en bytes y lee respuestas o DLT desde offsets capturados antes
 * de enviar. Usa un grupo único para no compartir histórico con otros tests.
 */
final class PaymentCheckoutKafkaProbe implements AutoCloseable {
  static final String COMMANDS = "payments.checkout-commands";
  static final String REPLIES = "ordering.checkout-replies";
  static final String DLT = "payments.checkout-commands-dlt";
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  private final KafkaProducer<String, byte[]> producer;
  private final KafkaConsumer<String, byte[]> consumer;

  PaymentCheckoutKafkaProbe(String bootstrapServers) {
    Properties producerProperties = new Properties();
    producerProperties.put(BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    producerProperties.put(KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
    producerProperties.put(VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
    producerProperties.put(ACKS_CONFIG, "all");
    producer = new KafkaProducer<>(producerProperties);

    Properties consumerProperties = new Properties();
    consumerProperties.put(BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    consumerProperties.put(GROUP_ID_CONFIG, "payment-checkout-probe-" + UUID.randomUUID());
    consumerProperties.put(KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
    consumerProperties.put(VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
    consumerProperties.put(AUTO_OFFSET_RESET_CONFIG, "earliest");
    consumerProperties.put(ENABLE_AUTO_COMMIT_CONFIG, "false");
    consumer = new KafkaConsumer<>(consumerProperties);
  }

  int sendCommand(String key, String json) {
    return send(new ProducerRecord<>(COMMANDS, key, json.getBytes(UTF_8)));
  }

  int sendCommand(String key, String json, String traceparent) {
    ProducerRecord<String, byte[]> record =
        new ProducerRecord<>(COMMANDS, key, json.getBytes(UTF_8));
    record
        .headers()
        .add("traceparent", traceparent.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return send(record);
  }

  int sendCommand(int partition, String key, String json) {
    return send(new ProducerRecord<>(COMMANDS, partition, key, json.getBytes(UTF_8)));
  }

  Map<TopicPartition, Long> endOffsets(String topic) {
    return consumer.endOffsets(partitions(topic));
  }

  List<ConsumerRecord<String, byte[]>> read(
      String topic, Map<TopicPartition, Long> from, int expected) {
    return read(topic, from, expected, Duration.ofMillis(500));
  }

  List<ConsumerRecord<String, byte[]>> read(
      String topic, Map<TopicPartition, Long> from, int expected, Duration quiet) {
    List<TopicPartition> partitions = new ArrayList<>(from.keySet());
    consumer.assign(partitions);
    partitions.forEach(partition -> consumer.seek(partition, from.get(partition)));
    List<ConsumerRecord<String, byte[]>> records = new ArrayList<>();
    Awaitility.await()
        .atMost(TIMEOUT)
        .pollInterval(Duration.ofMillis(100))
        .until(
            () -> {
              consumer.poll(Duration.ofMillis(200)).forEach(records::add);
              return records.size() >= expected;
            });
    consumer.poll(quiet).forEach(records::add);
    return records;
  }

  private List<TopicPartition> partitions(String topic) {
    return producer.partitionsFor(topic).stream()
        .map(PartitionInfo::partition)
        .map(partition -> new TopicPartition(topic, partition))
        .toList();
  }

  private int send(ProducerRecord<String, byte[]> record) {
    try {
      RecordMetadata metadata = producer.send(record).get(30, TimeUnit.SECONDS);
      return metadata.partition();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while publishing a test command", interrupted);
    } catch (java.util.concurrent.ExecutionException
        | java.util.concurrent.TimeoutException failure) {
      throw new IllegalStateException("Could not publish a test command", failure);
    }
  }

  @Override
  public void close() {
    producer.close();
    consumer.close();
  }
}
