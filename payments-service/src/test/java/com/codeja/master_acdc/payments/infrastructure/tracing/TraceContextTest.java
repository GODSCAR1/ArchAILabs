package com.codeja.master_acdc.payments.infrastructure.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Lab S26: el contexto W3C se guarda con el mensaje y se restaura al publicarlo. */
class TraceContextTest {
  private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
  private static final String SPAN = "00f067aa0ba902b7";

  private final OpenTelemetrySdk otel =
      OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder().build()).build();
  private final OtelTracer tracer =
      new OtelTracer(otel.getTracer("test"), new OtelCurrentTraceContext(), event -> {});
  private final TraceContext trace = new TraceContext(tracer, ObservationRegistry.NOOP);

  @AfterEach
  void closeSdk() {
    otel.close();
  }

  @Test
  @DisplayName("Un traceparent válido se restaura como padre, con su flag de muestreo")
  void should_continue_stored_trace_when_traceparent_is_valid() {
    assertThat(captureInside("00-" + TRACE + "-" + SPAN + "-01"))
        .startsWith("00-" + TRACE + "-")
        .endsWith("-01");
    // Un padre no muestreado da un span que no graba: o no se guarda nada o se continúa su traza.
    assertThat(captureInside("00-" + TRACE + "-" + SPAN + "-00"))
        .satisfiesAnyOf(
            value -> assertThat(value).isNull(),
            value -> assertThat(value).startsWith("00-" + TRACE + "-"));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "",
        "00-" + TRACE + "-" + SPAN,
        "01-" + TRACE + "-" + SPAN + "-01",
        "00-4BF92F3577B34DA6A3CE929D0E0E4736-" + SPAN + "-01",
        "00-" + TRACE + "-00f067aa0ba902-01",
        "00-" + TRACE + "-" + SPAN + "-1",
        "00-" + TRACE + "-" + SPAN + "-zz",
        "00-00000000000000000000000000000000-" + SPAN + "-01",
        "00-" + TRACE + "-0000000000000000-01"
      })
  @DisplayName("Sin contexto válido se inicia una traza nueva, nunca la guardada")
  void should_start_new_trace_when_traceparent_is_missing_or_invalid(
      @Nullable String traceparent) {
    String captured = captureInside(traceparent);

    assertThat(captured).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]").doesNotContain(TRACE);
  }

  @Test
  @DisplayName("Fuera de un span no se guarda contexto")
  void should_capture_nothing_when_there_is_no_span() {
    assertThat(trace.capture()).isNull();
    assertThat(TraceContext.noop().capture()).isNull();
    assertThat(trace.observations()).isSameAs(ObservationRegistry.NOOP);
  }

  @Test
  @DisplayName("Un span sin identificadores válidos no produce traceparent")
  void should_capture_nothing_when_span_ids_are_missing_or_zero() {
    assertThat(captureWith("00000000000000000000000000000000", SPAN, true)).isNull();
    assertThat(captureWith(null, SPAN, true)).isNull();
    assertThat(captureWith(TRACE, null, true)).isNull();
  }

  @Test
  @DisplayName("El flag de muestreo del span actual pasa al traceparent")
  void should_keep_sampling_flag_when_capturing() {
    assertThat(captureWith(TRACE, SPAN, true)).isEqualTo("00-" + TRACE + "-" + SPAN + "-01");
    assertThat(captureWith(TRACE, SPAN, false)).isEqualTo("00-" + TRACE + "-" + SPAN + "-00");
  }

  private @Nullable String captureInside(@Nullable String traceparent) {
    AtomicReference<String> captured = new AtomicReference<>();
    trace.inScope(traceparent, () -> captured.set(trace.capture()));
    return captured.get();
  }

  private static @Nullable String captureWith(
      @Nullable String traceId, @Nullable String spanId, boolean sampled) {
    Tracer mocked = mock(Tracer.class);
    Span span = mock(Span.class);
    io.micrometer.tracing.TraceContext context = mock(io.micrometer.tracing.TraceContext.class);
    when(mocked.currentSpan()).thenReturn(span);
    when(span.isNoop()).thenReturn(false);
    when(span.context()).thenReturn(context);
    when(context.traceId()).thenReturn(traceId);
    when(context.spanId()).thenReturn(spanId);
    when(context.sampled()).thenReturn(sampled);
    return new TraceContext(mocked, ObservationRegistry.NOOP).capture();
  }
}
