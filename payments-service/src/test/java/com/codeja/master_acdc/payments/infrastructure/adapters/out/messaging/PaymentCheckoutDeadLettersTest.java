package com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.support.SendResult;

class PaymentCheckoutDeadLettersTest {
  private static final String TOPIC = "payments.checkout-commands";

  @Test
  @DisplayName("DLT conserva bytes y metadatos de origen")
  void should_publish_to_dlt_with_same_partition_and_key_when_send_is_confirmed() {
    List<ProducerRecord<Object, Object>> sent = new ArrayList<>();
    DeadLetterPublishingRecoverer recoverer =
        PaymentCheckoutDeadLetters.recoverer(operations(sent, true));
    ConsumerRecord<String, String> record =
        new ConsumerRecord<>(TOPIC, 3, 7L, "saga-key", "{\"payload\":{}}");

    recoverer.accept(record, new IllegalStateException("poison"));

    assertThat(sent).hasSize(1);
    ProducerRecord<Object, Object> published = sent.get(0);
    assertThat(published.topic()).isEqualTo("payments.checkout-commands-dlt");
    assertThat(published.partition()).isEqualTo(3);
    assertThat(published.key()).isEqualTo("saga-key");
    assertThat(published.headers().lastHeader("kafka_dlt-original-topic").value())
        .isEqualTo(TOPIC.getBytes(UTF_8));
  }

  @Test
  @DisplayName("DLT indisponible mantiene el registro y el presupuesto")
  void should_fail_when_dlt_does_not_confirm() {
    DeadLetterPublishingRecoverer recoverer =
        PaymentCheckoutDeadLetters.recoverer(operations(new ArrayList<>(), false));
    ConsumerRecord<String, String> record =
        new ConsumerRecord<>(TOPIC, 0, 1L, "saga-key", "{\"payload\":{}}");

    assertThatThrownBy(() -> recoverer.accept(record, new IllegalStateException("poison")))
        .isInstanceOf(RuntimeException.class);
  }

  private static KafkaOperations<Object, Object> operations(
      List<ProducerRecord<Object, Object>> sent, boolean confirmed) {
    KafkaOperations<Object, Object> operations = mock(KafkaOperations.class);
    when(operations.send(org.mockito.ArgumentMatchers.<ProducerRecord<Object, Object>>any()))
        .thenAnswer(
            invocation -> {
              ProducerRecord<Object, Object> record = invocation.getArgument(0);
              sent.add(record);
              if (!confirmed) {
                return CompletableFuture.<SendResult<Object, Object>>failedFuture(
                    new IllegalStateException("dlt down"));
              }
              RecordMetadata metadata =
                  new RecordMetadata(
                      new TopicPartition(record.topic(), record.partition()), 0L, 0, 0L, 0, 0);
              return CompletableFuture.completedFuture(new SendResult<>(record, metadata));
            });
    return operations;
  }
}
