package com.codeja.master_acdc.payments.infrastructure.adapters.in.web;

import com.codeja.master_acdc.payments.domain.model.AuthorizationRequest;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

final class PaymentWebMapper {
  private PaymentWebMapper() {}

  static AuthorizationRequest request(String subject, String key, PaymentRequest body) {
    return new AuthorizationRequest(subject, key, body.amount(), body.currency());
  }

  record PaymentRequest(
      @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal amount,
      @NotBlank @Size(max = 32) String currency) {}

  record PaymentResponse(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status) {}
}
