package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

import com.codeja.master_acdc.ordering.domain.model.PaymentResult;
import java.math.BigDecimal;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

@FeignClient(
    name = "payments",
    url = "${shop.payments.base-url}",
    configuration = PaymentsFeignConfiguration.class)
public interface PaymentsFeignClient {
  @PostMapping("/authorizations")
  Response authorize(@RequestHeader("Idempotency-Key") String key, @RequestBody Request request);

  record Request(BigDecimal amount, String currency) {}

  record Response(PaymentResult status) {}
}
