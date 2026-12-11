package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.application.RefundPaymentService;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.application.port.RefundPaymentCommand;
import com.codeja.master_acdc.payments.application.port.RefundPaymentUseCase;
import com.codeja.master_acdc.payments.application.port.RefundStart;
import com.codeja.master_acdc.payments.domain.exception.PaymentGatewayInfrastructureException;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.math.BigDecimal;
import java.util.Objects;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientException;

/**
 * Devolución en tres tramos. Un fallo de la pasarela se relanza como infraestructura: el consumidor
 * lo reintenta sin agotamiento y nunca lo manda al DLT.
 */
final class TransactionalRefundPayment implements RefundPaymentUseCase {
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
          if (!start.needsGateway()) {
            return start.detail();
          }
          callGateway(command, start);
          return Objects.requireNonNull(
              transactions.execute(status -> service.complete(command)), "refund outcome");
        });
  }

  private void callGateway(RefundPaymentCommand command, RefundStart start) {
    BigDecimal total = Objects.requireNonNull(start.total(), "a charged payment has a total");
    String currency = Objects.requireNonNull(start.currency(), "a charged payment has a currency");
    try {
      gateway.refund(command.sagaId(), total, currency);
    } catch (RestClientException | CallNotPermittedException | BulkheadFullException failure) {
      throw new PaymentGatewayInfrastructureException(
          "refund could not reach the payment gateway", failure);
    }
  }
}
