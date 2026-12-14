package com.codeja.master_acdc;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.ClassUtils;

/**
 * Lab S26: con los endpoints OTLP presentes (en el compose llegan como variables de entorno
 * MANAGEMENT_OPENTELEMETRY_*_EXPORT_OTLP_ENDPOINT), la configuración real del servicio exporta
 * trazas y logs con su nombre, y cada log lleva el traceId y el spanId de su span. Solo arranca la
 * auto-configuración de OpenTelemetry con application.properties: el contexto único de los IT sigue
 * sin endpoints y sin exportar, y aquí no hacen falta contenedores.
 */
class OtlpExportTest {
  private static final String SERVICE = "ordering-service";
  private static final String TRACES = "management.opentelemetry.tracing.export.otlp.endpoint";
  private static final String LOGS = "management.opentelemetry.logging.export.otlp.endpoint";

  @Test
  @DisplayName("Servicios exportan con identidad estable")
  void should_export_traces_and_logs_with_the_service_name_when_endpoints_are_present() {
    OtlpCollectorStub collector = OtlpCollectorStub.start();
    try {
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withConfiguration(AutoConfigurations.of(openTelemetryAutoConfigurations()))
          .withPropertyValues(
              TRACES + "=" + collector.url("/v1/traces"), LOGS + "=" + collector.url("/v1/logs"))
          .run(
              context ->
                  exportSpanWithLog(
                      collector,
                      context.getBean(Tracer.class),
                      context.getBean(OpenTelemetry.class)));
    } finally {
      collector.stop();
    }
  }

  private static void exportSpanWithLog(
      OtlpCollectorStub collector, Tracer tracer, OpenTelemetry openTelemetry) {
    assertThat(openTelemetry).isInstanceOf(OpenTelemetrySdk.class);
    String message = "otlp-export-" + UUID.randomUUID();
    Span span = tracer.nextSpan().name("otlp-export").start();
    try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
      log(openTelemetry, message);
    } finally {
      span.end();
    }
    ((OpenTelemetrySdk) openTelemetry).getSdkTracerProvider().forceFlush().join(10, SECONDS);
    ((OpenTelemetrySdk) openTelemetry).getSdkLoggerProvider().forceFlush().join(10, SECONDS);

    byte[] service = SERVICE.getBytes(UTF_8);
    byte[] traceId = HexFormat.of().parseHex(span.context().traceId());
    byte[] spanId = HexFormat.of().parseHex(span.context().spanId());
    assertThat(collector.bodies("/v1/traces"))
        .anySatisfy(
            body ->
                assertThat(body)
                    .containsSequence(service)
                    .containsSequence(traceId)
                    .containsSequence(spanId));
    assertThat(collector.bodies("/v1/logs"))
        .anySatisfy(
            body ->
                assertThat(body)
                    .containsSequence(service)
                    .containsSequence(message.getBytes(UTF_8))
                    .containsSequence(traceId)
                    .containsSequence(spanId));
  }

  /** Escribe con el mismo appender que logback-spring.xml, conectado al SDK de este contexto. */
  private static void log(OpenTelemetry openTelemetry, String message) {
    LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
    OpenTelemetryAppender appender = new OpenTelemetryAppender();
    appender.setContext(loggerContext);
    appender.setOpenTelemetry(openTelemetry);
    appender.start();
    Logger logger = loggerContext.getLogger(OtlpExportTest.class);
    logger.addAppender(appender);
    try {
      logger.info(message);
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  /**
   * La auto-configuración de Boot para el SDK de OpenTelemetry y para Micrometer Tracing, sin la de
   * Zipkin ni la de Brave: el proyecto exporta solo por OTLP y sus clases no están en el classpath.
   */
  private static Class<?>[] openTelemetryAutoConfigurations() {
    ClassLoader loader = OtlpExportTest.class.getClassLoader();
    List<String> names = ImportCandidates.load(AutoConfiguration.class, loader).getCandidates();
    return names.stream()
        .filter(
            name ->
                name.startsWith("org.springframework.boot.opentelemetry.")
                    || name.startsWith("org.springframework.boot.micrometer.tracing."))
        .filter(name -> !name.contains(".zipkin.") && !name.contains(".brave."))
        .map(name -> ClassUtils.resolveClassName(name, loader))
        .toArray(Class<?>[]::new);
  }
}
