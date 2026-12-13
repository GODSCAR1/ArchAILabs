package com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.handler.PropagatingSenderTracingObservationHandler;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelPropagator;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.Serializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutCommandKafkaRelayTraceTest {
  private static final String TRACE_ID = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String SPAN_ID = "0123456789abcdef";
  private static final String TOPIC = "payments.checkout-commands";
  private static final String MESSAGE =
      """
      {"eventId":"0b8f6c1e-6f0a-4f43-9d0c-2a1f4f1f6a55","type":"CapturePayment","version":1,
       "occurredAt":"2026-12-03T10:00:00Z","sagaId":"1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
       "orderId":"1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11","payload":{}}
      """;

  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final TransactionTemplate transactions = mock(TransactionTemplate.class);
  private final OpenTelemetrySdk otel = sdk();
  private final OtelTracer tracer =
      new OtelTracer(otel.getTracer("test"), new OtelCurrentTraceContext(), event -> {});
  private MockProducer<Object, Object> producer;
  private CheckoutCommandKafkaRelay relay;

  @BeforeEach
  void setUp() {
    producer = producer();
    relay =
        new CheckoutCommandKafkaRelay(
            jdbc,
            transactions,
            factory(producer),
            new TraceContext(tracer, registry(otel, tracer)));
    org.mockito.Mockito.doAnswer(
            call -> {
              Consumer<TransactionStatus> callback = call.getArgument(0);
              callback.accept(null);
              return null;
            })
        .when(transactions)
        .executeWithoutResult(any());
    when(jdbc.query(anyString(), any(RowMapper.class), any()))
        .thenAnswer(
            call -> {
              RowMapper<?> mapper = call.getArgument(1);
              ResultSet row = mock(ResultSet.class);
              when(row.getLong("id")).thenReturn(10L);
              when(row.getObject("saga_id", UUID.class)).thenReturn(UUID.randomUUID());
              when(row.getString("topic")).thenReturn(TOPIC);
              when(row.getString("message")).thenReturn(MESSAGE);
              when(row.getString("traceparent"))
                  .thenReturn("00-" + TRACE_ID + "-" + SPAN_ID + "-01");
              return List.of(mapper.mapRow(row, 0));
            });
    when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
  }

  @AfterEach
  void close_sdk() {
    otel.close();
  }

  @Test
  @DisplayName("Relay ajeno no sustituye la traza de origen")
  void should_inject_stored_trace_id_when_command_is_published() {
    relay.publishPending();

    assertThat(producer.history()).hasSize(1);
    assertThat(traceId(producer.history().getFirst())).isEqualTo(TRACE_ID);
  }

  private static String traceId(ProducerRecord<Object, Object> record) {
    Header header = record.headers().lastHeader("traceparent");
    assertThat(header).isNotNull();
    String value = new String(header.value(), StandardCharsets.UTF_8);
    assertThat(value).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
    return value.substring(3, 35);
  }

  private static OpenTelemetrySdk sdk() {
    return OpenTelemetrySdk.builder()
        .setTracerProvider(SdkTracerProvider.builder().build())
        .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
        .build();
  }

  private static ObservationRegistry registry(OpenTelemetrySdk otel, OtelTracer tracer) {
    OtelPropagator propagator =
        new OtelPropagator(otel.getPropagators(), otel.getTracer("propagator"));
    ObservationRegistry registry = ObservationRegistry.create();
    registry.observationConfig().observationHandler(new DefaultTracingObservationHandler(tracer));
    registry
        .observationConfig()
        .observationHandler(new PropagatingSenderTracingObservationHandler<>(tracer, propagator));
    return registry;
  }

  private static MockProducer<Object, Object> producer() {
    return new MockProducer<>(true, null, BYTES, BYTES) {
      @Override
      public void close() {}

      @Override
      public void close(Duration timeout) {}
    };
  }

  private static final Serializer<Object> BYTES =
      (topic, data) -> data == null ? null : data.toString().getBytes(StandardCharsets.UTF_8);

  private static ProducerFactory<Object, Object> factory(MockProducer<Object, Object> producer) {
    return new DefaultKafkaProducerFactory<>(Map.of("bootstrap.servers", "localhost:9092")) {
      @Override
      public Producer<Object, Object> createProducer() {
        return producer;
      }
    };
  }
}
