package com.codeja.master_acdc.inventory.infrastructure.tracing;

import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.jspecify.annotations.Nullable;

/**
 * Captura y restaura el contexto W3C de una operación sin acoplarla al dominio. El metadato se
 * guarda con el mensaje durable y se recupera al publicarlo (lab S26).
 */
public final class TraceContext {
  private static final String ZERO_TRACE = "00000000000000000000000000000000";
  private static final String ZERO_SPAN = "0000000000000000";

  private final Tracer tracer;
  private final ObservationRegistry observations;

  public TraceContext(Tracer tracer, ObservationRegistry observations) {
    this.tracer = tracer;
    this.observations = observations;
  }

  public static TraceContext noop() {
    return new TraceContext(Tracer.NOOP, ObservationRegistry.NOOP);
  }

  /** traceparent del span actual; {@code null} si la escritura no ocurre dentro de un span. */
  @Nullable public String capture() {
    Span span = tracer.currentSpan();
    if (span == null || span.isNoop()) {
      return null;
    }
    String traceId = span.context().traceId();
    String spanId = span.context().spanId();
    if (traceId == null || spanId == null || ZERO_TRACE.equals(traceId)) {
      return null;
    }
    String flags = Boolean.TRUE.equals(span.context().sampled()) ? "01" : "00";
    return "00-" + traceId + "-" + spanId + "-" + flags;
  }

  /** Abre un scope aislado con el padre guardado; sin contexto válido inicia una traza nueva. */
  public void inScope(@Nullable String traceparent, Runnable action) {
    Span span = parent(traceparent);
    try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
      action.run();
    } finally {
      span.end();
    }
  }

  public ObservationRegistry observations() {
    return observations;
  }

  private Span parent(@Nullable String traceparent) {
    Parent parsed = Parent.parse(traceparent);
    if (parsed == null) {
      return tracer.spanBuilder().setNoParent().name("outbox relay").start();
    }
    return tracer
        .spanBuilder()
        .setParent(
            tracer
                .traceContextBuilder()
                .traceId(parsed.traceId())
                .spanId(parsed.spanId())
                .sampled(parsed.sampled())
                .build())
        .name("outbox relay")
        .start();
  }

  private record Parent(String traceId, String spanId, boolean sampled) {
    @Nullable static Parent parse(@Nullable String traceparent) {
      if (traceparent == null) {
        return null;
      }
      String[] parts = traceparent.split("-");
      if (parts.length != 4
          || !"00".equals(parts[0])
          || !hex(parts[1], 32)
          || !hex(parts[2], 16)
          || !hex(parts[3], 2)
          || ZERO_TRACE.equals(parts[1])
          || ZERO_SPAN.equals(parts[2])) {
        return null;
      }
      return new Parent(parts[1], parts[2], (Integer.parseInt(parts[3], 16) & 1) == 1);
    }

    private static boolean hex(String value, int length) {
      if (value.length() != length) {
        return false;
      }
      for (int index = 0; index < value.length(); index++) {
        char character = value.charAt(index);
        if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
          return false;
        }
      }
      return true;
    }
  }
}
