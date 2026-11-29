package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

import com.codeja.master_acdc.ordering.domain.exception.PaymentTimeoutException;
import com.codeja.master_acdc.ordering.domain.exception.PaymentUnavailableException;
import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import com.codeja.master_acdc.ordering.domain.model.PaymentResult;
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
import feign.FeignException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PaymentsAdapter implements PaymentGateway {
  private static final Logger LOG = LoggerFactory.getLogger(PaymentsAdapter.class);
  private final PaymentsFeignClient client;

  public PaymentsAdapter(PaymentsFeignClient client) {
    this.client = client;
  }

  @Override
  public PaymentResult authorize(UUID orderId, PaymentAttempt attempt) {
    try {
      var response =
          client.authorize(
              "order-" + orderId + "-" + attempt.number(),
              new PaymentsFeignClient.Request(attempt.amount(), "COP"));
      if (response == null || response.status() == null) {
        throw new PaymentUnavailableException(
            new IllegalStateException("payment response has no status"));
      }
      return response.status();
    } catch (PaymentDeclinedResponse failure) {
      if (failure.type().isEmpty()) {
        LOG.warn("Payment authorization rejected: HTTP {}", failure.status());
      } else {
        LOG.warn(
            "Payment authorization rejected: HTTP {}, type {}", failure.status(), failure.type());
      }
      return PaymentResult.DECLINED;
    } catch (FeignException failure) {
      if (failure.getCause() instanceof SocketTimeoutException
          || failure.getCause() instanceof HttpTimeoutException) {
        throw new PaymentTimeoutException(failure);
      }
      throw new PaymentUnavailableException(failure);
    }
  }
}
