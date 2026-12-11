package com.codeja.master_acdc.payments.infrastructure.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Deja en el log cada transición del circuito de la pasarela para poder seguir su estado. */
final class PaymentGatewayCircuitBreakerLogger {
  private static final Logger LOG =
      LoggerFactory.getLogger(PaymentGatewayCircuitBreakerLogger.class);

  PaymentGatewayCircuitBreakerLogger(CircuitBreakerRegistry registry) {
    CircuitBreaker breaker = registry.circuitBreaker("paymentGateway");
    breaker
        .getEventPublisher()
        .onStateTransition(
            transition ->
                LOG.info(
                    "circuit-breaker paymentGateway state {} -> {}",
                    transition.getStateTransition().getFromState(),
                    transition.getStateTransition().getToState()));
  }
}
