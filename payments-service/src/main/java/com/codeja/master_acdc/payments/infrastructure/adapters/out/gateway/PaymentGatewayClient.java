package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/** Contrato HTTP de la pasarela externa simulada; la clave viaja en {@code Idempotency-Key}. */
@HttpExchange
public interface PaymentGatewayClient {
  @PostExchange("/payments")
  CaptureResponse capture(
      @RequestHeader("Idempotency-Key") String idempotencyKey, @RequestBody CaptureRequest request);

  @PostExchange("/payments/{sagaId}/refunds")
  RefundResponse refund(
      @RequestHeader("Idempotency-Key") String idempotencyKey,
      @PathVariable("sagaId") UUID sagaId,
      @RequestBody RefundRequest request);

  record CaptureRequest(String amount, String currency) {}

  record RefundRequest(String amount, String currency) {}

  record CaptureResponse(String status) {}

  record RefundResponse(String status) {}
}
