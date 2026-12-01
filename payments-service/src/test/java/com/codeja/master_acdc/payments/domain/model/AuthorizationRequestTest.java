package com.codeja.master_acdc.payments.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuthorizationRequestTest {
  @Test
  @DisplayName("La repetición coincide solo si importe y moneda coinciden")
  void should_match_when_amount_and_currency_are_equal() {
    var request = new AuthorizationRequest("user", "key", new BigDecimal("1.00"), "COP");
    assertThat(request.matches(BigDecimal.ONE, "COP")).isTrue();
    assertThat(request.matches(new BigDecimal("2"), "COP")).isFalse();
    assertThat(request.matches(BigDecimal.ONE, "USD")).isFalse();
  }

  @Test
  @DisplayName("La autorización exige datos válidos")
  void should_reject_when_authorization_data_is_invalid() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuthorizationRequest(null, "key", BigDecimal.ONE, "COP"));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuthorizationRequest(" ", "key", BigDecimal.ONE, "COP"));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuthorizationRequest("user", null, BigDecimal.ONE, "COP"));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuthorizationRequest("user", " ", BigDecimal.ONE, "COP"));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuthorizationRequest("user", "key", null, "COP"));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuthorizationRequest("user", "key", BigDecimal.ZERO, "COP"));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuthorizationRequest("user", "key", BigDecimal.ONE, null));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new AuthorizationRequest("user", "key", BigDecimal.ONE, " "));
    assertThat(new AuthorizationRequest("user", "key", BigDecimal.ONE, "COP").amount())
        .isEqualTo(BigDecimal.ONE);
  }
}
