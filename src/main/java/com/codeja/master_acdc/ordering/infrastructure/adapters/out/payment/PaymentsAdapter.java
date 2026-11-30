package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

import com.codeja.master_acdc.ordering.domain.exception.PaymentTimeoutException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import com.codeja.master_acdc.ordering.domain.model.PaymentResult;
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.UUID;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

public final class PaymentsAdapter implements PaymentGateway {
  private final PaymentsClient client;

  public PaymentsAdapter(PaymentsClient client) {
    this.client = client;
  }

  @Override
  public PaymentResult authorize(UUID orderId, PaymentAttempt attempt) {
    try {
      var response =
          client.authorize(
              "order-" + orderId + "-" + attempt.number(),
              new PaymentsClient.Request(attempt.amount(), "COP"));
      if (response == null || response.status() == null) {
        throw new PaymentUnavailableException(
            new IllegalStateException("payment response has no status"));
      }
      return response.status();
    } catch (PaymentDeclinedResponse failure) {
      return PaymentResult.DECLINED;
    } catch (ResourceAccessException failure) {
      if (isTimeout(failure)) {
        throw new PaymentTimeoutException(failure);
      }
      throw new PaymentUnavailableException(failure);
    } catch (RestClientException failure) {
      throw new PaymentUnavailableException(failure);
    }
  }

  private boolean isTimeout(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException) {
        return true;
      }
    }
    return false;
  }
}
