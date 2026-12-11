package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import com.codeja.master_acdc.payments.domain.exception.PaymentCapacityExceededException;
import com.codeja.master_acdc.payments.domain.exception.PaymentGatewayUnavailableException;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

/**
 * Adaptador HTTP del puerto {@link PaymentGateway}. Invoca la cadena de resiliencia y traduce su
 * resultado fuera de ella: solo una conexión rechazada o un timeout de conexión garantizan que la
 * petición no salió; cualquier otro fallo tras enviarla puede haber cobrado.
 */
public final class PaymentGatewayAdapter implements PaymentGateway {
  private static final int CURRENCY_SCALE = 2;

  private final PaymentGatewayInvoker invoker;

  public PaymentGatewayAdapter(PaymentGatewayInvoker invoker) {
    this.invoker = invoker;
  }

  @Override
  public CaptureOutcome capture(UUID sagaId, BigDecimal total, String currency) {
    PaymentGatewayCallContext context = new PaymentGatewayCallContext();
    try {
      invoker.capture(context, key("capture-", sagaId), amount(total), currency);
      return CaptureOutcome.APPROVED;
    } catch (PaymentGatewayUnavailableException failure) {
      return CaptureOutcome.GATEWAY_UNAVAILABLE;
    } catch (PaymentCapacityExceededException failure) {
      return CaptureOutcome.CAPACITY_EXCEEDED;
    } catch (CallNotPermittedException | BulkheadFullException | RestClientException failure) {
      return rejection(failure, context);
    }
  }

  @Override
  public void refund(UUID sagaId, BigDecimal total, String currency) {
    invoker.refund(key("refund-", sagaId), sagaId, amount(total), currency);
  }

  private static CaptureOutcome rejection(
      RuntimeException failure, PaymentGatewayCallContext context) {
    if (failure instanceof CallNotPermittedException) {
      return context.sent()
          ? CaptureOutcome.CAPTURED_NO_RESPONSE
          : CaptureOutcome.GATEWAY_UNAVAILABLE;
    }
    if (failure instanceof BulkheadFullException) {
      return context.sent()
          ? CaptureOutcome.CAPTURED_NO_RESPONSE
          : CaptureOutcome.CAPACITY_EXCEEDED;
    }
    if (failure instanceof HttpClientErrorException client) {
      return status(client.getStatusCode().value());
    }
    if (failure instanceof ResourceAccessException) {
      return context.sent() ? CaptureOutcome.CAPTURED_NO_RESPONSE : CaptureOutcome.NO_RESPONSE;
    }
    return CaptureOutcome.CAPTURED_NO_RESPONSE;
  }

  private static CaptureOutcome status(int status) {
    return status == 400 ? CaptureOutcome.DECLINED : CaptureOutcome.CAPTURED_NO_RESPONSE;
  }

  private static String key(String prefix, UUID sagaId) {
    return prefix + sagaId;
  }

  private static String amount(BigDecimal total) {
    return total.setScale(CURRENCY_SCALE).toPlainString();
  }
}
