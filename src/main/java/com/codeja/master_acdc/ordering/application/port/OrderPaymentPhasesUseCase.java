package com.codeja.master_acdc.ordering.application.port;

import com.codeja.master_acdc.ordering.domain.model.PaymentAttempt;
import java.math.BigDecimal;

public interface OrderPaymentPhasesUseCase {
  PaymentAttempt start(ConfirmOrderCommand command, BigDecimal amount);

  void abandon(ConfirmOrderCommand command, boolean declined);

  OrderDetail settle(ConfirmOrderCommand command);
}
