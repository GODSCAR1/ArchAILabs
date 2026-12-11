package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.application.RefundPaymentService;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import com.codeja.master_acdc.payments.application.port.RefundStart;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.math.BigDecimal;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

/**
 * Devolución en tres tramos. Un fallo pasajero de la pasarela deja el pago en {@code REFUNDING} y
 * el comando se confirma sin respuesta: la SAGA reenvía la devolución al vencer su plazo. Un
 * rechazo 4xx propaga y sigue la política de inesperados del consumidor.
 */
final class TransactionalRefundPayment implements RefundPaymentUseCase {
  private static final Logger LOG = LoggerFactory.getLogger(TransactionalRefundPayment.class);

  private final RefundPaymentService service;
  private final PaymentGateway gateway;
  private final TransactionTemplate transactions;
  private final SagaGate gate;

  TransactionalRefundPayment(
      RefundPaymentService service,
      PaymentGateway gateway,
      TransactionTemplate transactions,
      SagaGate gate) {
    this.service = service;
    this.gateway = gateway;
    this.transactions = transactions;
    this.gate = gate;
  }

  @Override
  public PaymentDetail refund(RefundPaymentCommand command) {
    return gate.run(
        command.sagaId(),
        () -> {
          RefundStart start =
              Objects.requireNonNull(
                  transactions.execute(status -> service.start(command)), "refund start");
          if (!start.needsGateway() || !reachesGateway(command, start)) {
            return start.detail();
          }
          return Objects.requireNonNull(
              transactions.execute(status -> service.complete(command)), "refund outcome");
        });
  }

  private boolean reachesGateway(RefundPaymentCommand command, RefundStart start) {
    BigDecimal total = Objects.requireNonNull(start.total(), "a charged payment has a total");
    String currency = Objects.requireNonNull(start.currency(), "a charged payment has a currency");
    try {
      gateway.refund(command.sagaId(), total, currency);
      return true;
    } catch (HttpServerErrorException
        | ResourceAccessException
        | CallNotPermittedException
        | BulkheadFullException failure) {
      LOG.warn(
          "Refund for saga {} left pending: the payment gateway call failed",
          command.sagaId(),
          failure);
      return false;
    }
  }
}
