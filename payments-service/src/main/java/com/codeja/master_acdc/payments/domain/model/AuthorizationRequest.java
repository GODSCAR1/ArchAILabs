package com.codeja.master_acdc.payments.domain.model;

import java.math.BigDecimal;

public record AuthorizationRequest(String subject, String key, BigDecimal amount, String currency) {
  public AuthorizationRequest {
    if (subject == null
        || subject.isBlank()
        || key == null
        || key.isBlank()
        || amount == null
        || amount.signum() <= 0
        || currency == null
        || currency.isBlank()) {
      throw new IllegalArgumentException("Invalid authorization request");
    }
  }

  public boolean matches(BigDecimal otherAmount, String otherCurrency) {
    return amount.compareTo(otherAmount) == 0 && currency.equals(otherCurrency);
  }
}
