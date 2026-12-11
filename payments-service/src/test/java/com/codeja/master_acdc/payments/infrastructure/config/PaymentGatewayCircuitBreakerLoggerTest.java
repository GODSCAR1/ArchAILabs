package com.codeja.master_acdc.payments.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class PaymentGatewayCircuitBreakerLoggerTest {
  private final Logger logger =
      (Logger) LoggerFactory.getLogger(PaymentGatewayCircuitBreakerLogger.class);
  private final ListAppender<ILoggingEvent> capture = new ListAppender<>();

  @BeforeEach
  void attach() {
    capture.start();
    logger.addAppender(capture);
  }

  @AfterEach
  void detach() {
    logger.detachAppender(capture);
  }

  @Test
  @DisplayName("El circuito registra sus transiciones de estado")
  void should_log_state_transition_with_exact_format_when_circuit_changes_state() {
    CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
    new PaymentGatewayCircuitBreakerLogger(registry);

    registry.circuitBreaker("paymentGateway").transitionToOpenState();

    assertThat(capture.list)
        .filteredOn(event -> event.getLevel() == Level.INFO)
        .extracting(ILoggingEvent::getFormattedMessage)
        .containsExactly("circuit-breaker paymentGateway state CLOSED -> OPEN");
  }
}
