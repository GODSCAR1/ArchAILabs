package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.codeja.master_acdc.IntegrationTest;
import io.micrometer.tracing.Tracer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import tools.jackson.databind.json.JsonMapper;

class CatalogKafkaTraceIT extends IntegrationTest {
  private static final String TRACE_ID = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String TRACEPARENT = "00-" + TRACE_ID + "-0123456789abcdef-01";
  private static final Instant OCCURRED_AT = Instant.parse("2026-12-03T10:15:30Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private KafkaConnectionDetails kafka;
  @Autowired private Tracer tracer;

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_put_recovered_context_in_scope_when_stock_level_is_consumed() throws Exception {
    AtomicReference<String> consumerTrace = new AtomicReference<>();
    doAnswer(
            invocation -> {
              consumerTrace.set(tracer.currentSpan().context().traceId());
              return invocation.callRealMethod();
            })
        .when(spiedStock)
        .update(any());

    UUID product = UUID.randomUUID();
    try (KafkaProducer<String, byte[]> producer = producer()) {
      ProducerRecord<String, byte[]> record =
          new ProducerRecord<>(
              StockLevelEventsListener.STOCK_LEVELS_TOPIC,
              product.toString(),
              stockLevel(product, 5, 2));
      record.headers().add("traceparent", TRACEPARENT.getBytes(StandardCharsets.UTF_8));
      producer.send(record).get(10, TimeUnit.SECONDS);
    }

    Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> consumerTrace.get() != null);
    assertThat(consumerTrace.get()).isEqualTo(TRACE_ID);
  }

  private byte[] stockLevel(UUID productId, int available, long stockVersion) {
    Map<String, Object> event =
        Map.of(
            "eventId",
            UUID.randomUUID().toString(),
            "type",
            "StockLevelChanged",
            "version",
            1,
            "occurredAt",
            OCCURRED_AT.toString(),
            "productId",
            productId.toString(),
            "stockVersion",
            stockVersion,
            "payload",
            Map.of("available", available));
    return JSON.writeValueAsBytes(event);
  }

  private KafkaProducer<String, byte[]> producer() {
    Properties properties = new Properties();
    properties.put(
        ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", kafka.getBootstrapServers()));
    properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class);
    return new KafkaProducer<>(properties);
  }
}
