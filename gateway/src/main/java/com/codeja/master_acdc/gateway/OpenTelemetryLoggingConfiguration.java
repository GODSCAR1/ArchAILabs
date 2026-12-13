package com.codeja.master_acdc.gateway;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Configuration;

/**
 * Conecta el appender de Logback con el SDK gestionado por Boot; sin endpoint OTLP no exporta nada
 * (lab S26).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(OpenTelemetryAppender.class)
public class OpenTelemetryLoggingConfiguration implements InitializingBean {
  private final ObjectProvider<OpenTelemetry> openTelemetry;

  OpenTelemetryLoggingConfiguration(ObjectProvider<OpenTelemetry> openTelemetry) {
    this.openTelemetry = openTelemetry;
  }

  @Override
  public void afterPropertiesSet() {
    OpenTelemetry sdk = openTelemetry.getIfAvailable();
    if (sdk != null) {
      OpenTelemetryAppender.install(sdk);
    }
  }
}
