package com.codeja.master_acdc;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.status.Status;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

class OpenTelemetryLoggingIT extends IntegrationTest {
  @Autowired private Tracer tracer;

  @Test
  @DisplayName("El appender OTel se instala y escribe dentro del span sin errores")
  void should_log_without_errors_when_span_is_active() {
    LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
    Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
    Appender<?> otel = root.getAppender("OTEL");
    assertThat(otel).isInstanceOf(OpenTelemetryAppender.class);
    assertThat(otel.isStarted()).isTrue();
    int before = context.getStatusManager().getCopyOfStatusList().size();

    Span span = tracer.nextSpan().name("log-test").start();
    try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
      assertThat(tracer.currentSpan()).isNotNull();
      LoggerFactory.getLogger(OpenTelemetryLoggingIT.class).info("log inside an active span");
    } finally {
      span.end();
    }

    var statuses = context.getStatusManager().getCopyOfStatusList();
    assertThat(statuses.subList(before, statuses.size()))
        .as("el appender no debe fallar al escribir un log dentro de un span")
        .noneMatch(status -> status.getLevel() == Status.ERROR);
  }
}
