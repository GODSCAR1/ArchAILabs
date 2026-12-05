package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import com.codeja.master_acdc.payments.domain.exception.InvalidPaymentException;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.model.Payment;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Selección pura del comportamiento de la pasarela simulada por igualdad numérica de importe. No
 * conoce la base de datos ni la transacción: eso vive en {@link FakePaymentGateway}.
 */
public final class FakePaymentGatewayBehavior {
  private final BigDecimal declinedAmount;
  private final BigDecimal noResponseAmount;
  private final BigDecimal capturedNoResponseAmount;

  public FakePaymentGatewayBehavior(
      BigDecimal approvedAmount,
      BigDecimal declinedAmount,
      BigDecimal noResponseAmount,
      BigDecimal capturedNoResponseAmount) {
    List<BigDecimal> amounts =
        List.of(
            Objects.requireNonNull(approvedAmount, "approved amount is required"),
            Objects.requireNonNull(declinedAmount, "declined amount is required"),
            Objects.requireNonNull(noResponseAmount, "no-response amount is required"),
            Objects.requireNonNull(
                capturedNoResponseAmount, "captured-no-response amount is required"));
    amounts.forEach(FakePaymentGatewayBehavior::validateAmount);
    for (int first = 0; first < amounts.size(); first++) {
      for (int second = first + 1; second < amounts.size(); second++) {
        if (amounts.get(first).compareTo(amounts.get(second)) == 0) {
          throw new InvalidPaymentException("fake gateway amounts must be numerically distinct");
        }
      }
    }
    this.declinedAmount = declinedAmount;
    this.noResponseAmount = noResponseAmount;
    this.capturedNoResponseAmount = capturedNoResponseAmount;
  }

  CaptureOutcome outcome(BigDecimal amount) {
    Objects.requireNonNull(amount, "amount is required");
    if (amount.compareTo(declinedAmount) == 0) {
      return CaptureOutcome.DECLINED;
    }
    if (amount.compareTo(noResponseAmount) == 0) {
      return CaptureOutcome.NO_RESPONSE;
    }
    if (amount.compareTo(capturedNoResponseAmount) == 0) {
      return CaptureOutcome.CAPTURED_NO_RESPONSE;
    }
    return CaptureOutcome.APPROVED;
  }

  private static void validateAmount(BigDecimal amount) {
    if (amount.signum() < 0 || amount.compareTo(Payment.MAX_TOTAL) > 0) {
      throw new InvalidPaymentException("fake gateway amount is outside the contractual range");
    }
  }
}
