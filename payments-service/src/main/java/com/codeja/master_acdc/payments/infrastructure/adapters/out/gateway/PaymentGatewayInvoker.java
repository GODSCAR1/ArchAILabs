package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import com.codeja.master_acdc.payments.domain.exception.PaymentCapacityExceededException;
import com.codeja.master_acdc.payments.domain.exception.PaymentGatewayUnavailableException;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.UUID;
import org.springframework.web.client.RestClientException;

/**
 * Llamada HTTP a la pasarela con la cadena retry + circuito + bulkhead (instancia {@code
 * paymentGateway}). Lanza: las anotaciones deben ver los fallos reales. La traducción a {@code
 * CaptureOutcome} ocurre fuera de la cadena.
 */
public class PaymentGatewayInvoker {
  private final PaymentGatewayClient client;

  public PaymentGatewayInvoker(PaymentGatewayClient client) {
    this.client = client;
  }

  @Retry(name = "paymentGateway", fallbackMethod = "captureFallback")
  @CircuitBreaker(name = "paymentGateway")
  @Bulkhead(name = "paymentGateway")
  public void capture(
      PaymentGatewayCallContext context, String key, String amount, String currency) {
    try {
      client.capture(key, new PaymentGatewayClient.CaptureRequest(amount, currency));
    } catch (RestClientException failure) {
      if (!neverLeft(failure)) {
        context.markSent();
      }
      throw failure;
    }
  }

  @Retry(name = "paymentGateway")
  @CircuitBreaker(name = "paymentGateway")
  @Bulkhead(name = "paymentGateway")
  public void refund(String key, UUID sagaId, String amount, String currency) {
    client.refund(key, sagaId, new PaymentGatewayClient.RefundRequest(amount, currency));
  }

  // Fallback solo en la capa exterior y solo para los rechazos que garantizan que no se cobró.
  // Un circuito o bulkhead que rechaza un reintento tras un envío previo es incierto y se relanza.
  public void captureFallback(
      PaymentGatewayCallContext context,
      String key,
      String amount,
      String currency,
      Throwable failure) {
    if (failure instanceof CallNotPermittedException && !context.sent()) {
      throw new PaymentGatewayUnavailableException("payment gateway circuit is open");
    }
    if (failure instanceof BulkheadFullException && !context.sent()) {
      throw new PaymentCapacityExceededException("payment gateway capacity is exhausted");
    }
    if (failure instanceof RuntimeException runtime) {
      throw runtime;
    }
    throw new IllegalStateException("unexpected payment gateway failure", failure);
  }

  private static boolean neverLeft(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
        return true;
      }
    }
    return false;
  }
}
