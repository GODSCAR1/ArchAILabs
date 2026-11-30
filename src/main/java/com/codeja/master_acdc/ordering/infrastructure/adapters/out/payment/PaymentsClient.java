package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

import com.codeja.master_acdc.ordering.domain.model.PaymentResult;
import java.math.BigDecimal;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

@HttpExchange
public interface PaymentsClient {
  @PostExchange("/authorizations")
  Response authorize(@RequestHeader("Idempotency-Key") String key, @RequestBody Request request);

  record Request(BigDecimal amount, String currency) {}

  record Response(PaymentResult status) {}
}
