package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.UUID;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Adaptador HTTP del puerto {@link PaymentGateway}. Traduce el resultado de la llamada según la
 * tabla de fallos del design: solo una conexión rechazada o un timeout de conexión garantizan que
 * la petición no salió; cualquier otro fallo tras enviarla puede haber cobrado.
 */
public final class PaymentGatewayAdapter implements PaymentGateway {
  private static final int CURRENCY_SCALE = 2;

  private final PaymentGatewayClient client;

  public PaymentGatewayAdapter(PaymentGatewayClient client) {
    this.client = client;
  }

  @Override
  public CaptureOutcome capture(UUID sagaId, BigDecimal total, String currency) {
    try {
      client.capture(
          key("capture-", sagaId),
          new PaymentGatewayClient.CaptureRequest(amount(total), currency));
      return CaptureOutcome.APPROVED;
    } catch (RestClientResponseException failure) {
      return status(failure.getStatusCode().value());
    } catch (ResourceAccessException failure) {
      return neverLeft(failure) ? CaptureOutcome.NO_RESPONSE : CaptureOutcome.CAPTURED_NO_RESPONSE;
    } catch (RestClientException failure) {
      return CaptureOutcome.CAPTURED_NO_RESPONSE;
    }
  }

  @Override
  public void refund(UUID sagaId, BigDecimal total, String currency) {
    client.refund(
        key("refund-", sagaId),
        sagaId,
        new PaymentGatewayClient.RefundRequest(amount(total), currency));
  }

  private static CaptureOutcome status(int status) {
    return switch (status) {
      case 400 -> CaptureOutcome.DECLINED;
      case 503 -> CaptureOutcome.NO_RESPONSE;
      default -> CaptureOutcome.CAPTURED_NO_RESPONSE;
    };
  }

  private static boolean neverLeft(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
        return true;
      }
    }
    return false;
  }

  private static String key(String prefix, UUID sagaId) {
    return prefix + sagaId;
  }

  private static String amount(BigDecimal total) {
    return total.setScale(CURRENCY_SCALE).toPlainString();
  }
}
