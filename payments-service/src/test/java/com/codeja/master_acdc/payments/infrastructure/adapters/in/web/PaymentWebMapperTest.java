package com.codeja.master_acdc.payments.infrastructure.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentWebMapperTest {
  @Test
  @DisplayName("La petición de pago conserva sujeto, clave, importe y moneda")
  void should_map_request_when_payment_is_submitted() {
    var body = new PaymentWebMapper.PaymentRequest(new BigDecimal("123.45"), "COP");

    var request = PaymentWebMapper.request("subject", "key", body);

    assertThat(request.subject()).isEqualTo("subject");
    assertThat(request.key()).isEqualTo("key");
    assertThat(request.amount()).isEqualByComparingTo("123.45");
    assertThat(request.currency()).isEqualTo("COP");
  }
}
