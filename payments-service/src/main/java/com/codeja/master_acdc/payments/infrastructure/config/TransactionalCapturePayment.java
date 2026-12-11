package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.application.CapturePaymentService;
import com.codeja.master_acdc.payments.application.port.CapturePaymentCommand;
import com.codeja.master_acdc.payments.application.port.CapturePaymentUseCase;
import com.codeja.master_acdc.payments.application.port.CaptureStart;
import com.codeja.master_acdc.payments.application.port.PaymentDetail;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.port.PaymentGateway;
import java.util.Objects;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Captura en tres tramos: transacción 1 fija el pago en curso, la pasarela se llama sin transacción
 * y transacción 2 guarda el resultado y el outbox. La puerta por saga mantiene el orden.
 */
final class TransactionalCapturePayment implements CapturePaymentUseCase {
  private final CapturePaymentService service;
  private final PaymentGateway gateway;
  private final TransactionTemplate transactions;
  private final SagaGate gate;

  TransactionalCapturePayment(
      CapturePaymentService service,
      PaymentGateway gateway,
      TransactionTemplate transactions,
      SagaGate gate) {
    this.service = service;
    this.gateway = gateway;
    this.transactions = transactions;
    this.gate = gate;
  }

  @Override
  public PaymentDetail capture(CapturePaymentCommand command) {
    return gate.run(
        command.sagaId(),
        () -> {
          CaptureStart start =
              Objects.requireNonNull(
                  transactions.execute(status -> service.start(command)), "capture start");
          if (!start.needsGateway()) {
            return start.detail();
          }
          CaptureOutcome outcome =
              gateway.capture(command.sagaId(), command.total(), command.currency());
          return Objects.requireNonNull(
              transactions.execute(status -> service.complete(command, outcome)),
              "capture outcome");
        });
  }
}
