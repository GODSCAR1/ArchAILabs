package com.codeja.master_acdc.payments.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.payments.domain.model.AuthorizationRequest;
import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuthorizePaymentServiceTest {
  @Test
  @DisplayName("Importe autorizado")
  void should_authorize_when_amount_is_at_the_limit() {
    var service = new AuthorizePaymentService((request, result) -> result, BigDecimal.TEN);
    var request = new AuthorizationRequest("user", "key", BigDecimal.TEN, "COP");

    assertThat(service.authorize(request)).isEqualTo(AuthorizationResult.AUTHORIZED);
  }

  @Test
  @DisplayName("Importe superior al máximo")
  void should_decline_when_amount_exceeds_the_limit() {
    var service = new AuthorizePaymentService((request, result) -> result, BigDecimal.TEN);
    var request = new AuthorizationRequest("user", "key", new BigDecimal("10.01"), "COP");

    assertThat(service.authorize(request)).isEqualTo(AuthorizationResult.DECLINED);
  }
}
