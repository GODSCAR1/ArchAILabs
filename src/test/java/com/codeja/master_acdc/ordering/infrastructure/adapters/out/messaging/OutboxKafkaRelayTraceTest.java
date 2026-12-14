package com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

class OutboxKafkaRelayTraceTest {
  private static final String TOPIC = "ordering.order-events";
  private static final String TRACE_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
  private static final String TRACE_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
  private static final String SPAN = "0123456789abcdef";
  private static final String MESSAGE =
      """
      {"eventId":"0b8f6c1e-6f0a-4f43-9d0c-2a1f4f1f6a55","type":"OrderConfirmed","version":1,
       "occurredAt":"2026-12-03T10:00:00Z","orderId":"1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
       "aggregateVersion":3,"payload":{}}
      """;

  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final TransactionTemplate transactions = mock(TransactionTemplate.class);
  private final OpenTelemetrySdk otel = sdk();
  private final OtelTracer tracer =
      new OtelTracer(otel.getTracer("test"), new OtelCurrentTraceContext(), event -> {});
  private MockProducer<Object, Object> producer;
  private OutboxKafkaRelay relay;

  @BeforeEach
  void setUp() {
    producer =
        new MockProducer<>(true, null, BYTES, BYTES) {
          @Override
          public void close() {}

          @Override
          public void close(java.time.Duration timeout) {}
        };
    relay =
        new OutboxKafkaRelay(
            jdbc,
            transactions,
            factory(producer),
            TOPIC,
            new TraceContext(tracer, registry(otel, tracer)));
    org.mockito.Mockito.doAnswer(
            call -> {
              Consumer<TransactionStatus> callback = call.getArgument(0);
              callback.accept(null);
              return null;
            })
        .when(transactions)
        .executeWithoutResult(any());
  }

  @AfterEach
  void close_sdk() {
    otel.close();
  }

  @Test
  @DisplayName("Relay ajeno no sustituye la traza de origen")
  void should_inject_stored_trace_id_when_message_has_context() {
    givenPending(traceparent(TRACE_A));

    relay.publishPending();

    assertThat(traceIdOfOnlyRecord()).isEqualTo(TRACE_A);
    assertThat(tracer.currentSpan()).isNull();
  }

  @Test
  @DisplayName("Relay ajeno no sustituye la traza de origen")
  void should_restore_publisher_trace_when_stored_parent_differs() {
    givenPending(traceparent(TRACE_A));
    Span publisher = tracer.nextSpan().name("publisher").start();
    String publisherTrace = publisher.context().traceId();

    try (Tracer.SpanInScope ignored = tracer.withSpan(publisher)) {
      relay.publishPending();
      assertThat(traceIdOfOnlyRecord()).isEqualTo(TRACE_A);
      assertThat(tracer.currentSpan().context().traceId()).isEqualTo(publisherTrace);
    } finally {
      publisher.end();
    }
  }

  @Test
  @DisplayName("Mensajes anteriores siguen publicándose")
  void should_inject_new_trace_when_message_has_no_context() {
    givenPending((String) null);

    relay.publishPending();

    assertThat(traceIdOfOnlyRecord())
        .matches("[0-9a-f]{32}")
        .isNotEqualTo("00000000000000000000000000000000");
    assertThat(tracer.currentSpan()).isNull();
  }

  @Test
  @DisplayName("Lote de trazas distintas no mezcla contextos")
  void should_keep_each_trace_when_batch_has_different_contexts() {
    givenPending(traceparent(TRACE_A), traceparent(TRACE_B), null, "not-a-traceparent");

    relay.publishPending();

    List<String> traceIds = new ArrayList<>();
    for (ProducerRecord<Object, Object> record : producer.history()) {
      traceIds.add(traceId(record));
    }
    assertThat(traceIds).hasSize(4);
    assertThat(traceIds.get(0)).isEqualTo(TRACE_A);
    assertThat(traceIds.get(1)).isEqualTo(TRACE_B);
    assertThat(traceIds.get(2)).matches("[0-9a-f]{32}").isNotIn(TRACE_A, TRACE_B);
    assertThat(traceIds.get(3)).matches("[0-9a-f]{32}").isNotIn(TRACE_A, TRACE_B);
  }

  @Test
  @DisplayName("Reenvío conserva correlación e identidad")
  void should_keep_trace_id_when_same_message_is_republished() {
    givenPending(traceparent(TRACE_A));

    relay.publishPending();
    relay.publishPending();

    assertThat(producer.history()).hasSize(2);
    assertThat(producer.history())
        .allSatisfy(record -> assertThat(traceId(record)).isEqualTo(TRACE_A));
  }

  private String traceIdOfOnlyRecord() {
    assertThat(producer.history()).hasSize(1);
    return traceId(producer.history().getFirst());
  }

  private static String traceId(ProducerRecord<Object, Object> record) {
    Header header = record.headers().lastHeader("traceparent");
    assertThat(header).isNotNull();
    String value = new String(header.value(), StandardCharsets.UTF_8);
    assertThat(value).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
    return value.substring(3, 35);
  }

  private void givenPending(String... traceparents) {
    when(jdbc.query(anyString(), any(RowMapper.class), any()))
        .thenAnswer(
            call -> {
              RowMapper<?> mapper = call.getArgument(1);
              List<Object> rows = new ArrayList<>();
              for (int index = 0; index < traceparents.length; index++) {
                ResultSet row = mock(ResultSet.class);
                when(row.getLong("id")).thenReturn(10L + index);
                when(row.getString("aggregate_id"))
                    .thenReturn("1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11");
                when(row.getString("message")).thenReturn(MESSAGE);
                when(row.getString("traceparent")).thenReturn(traceparents[index]);
                rows.add(mapper.mapRow(row, index));
              }
              return rows;
            });
  }

  private static String traceparent(String traceId) {
    return "00-" + traceId + "-" + SPAN + "-01";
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
