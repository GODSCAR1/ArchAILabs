package com.codeja.master_acdc.payments.infrastructure.adapters.out.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.payments.domain.exception.InvalidPaymentException;
import com.codeja.master_acdc.payments.domain.model.CaptureOutcome;
import com.codeja.master_acdc.payments.domain.model.Payment;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FakePaymentGatewayBehaviorTest {
  private static final FakePaymentGatewayBehavior BEHAVIOR =
      new FakePaymentGatewayBehavior(
          new BigDecimal("10.00"),
          new BigDecimal("20.00"),
          new BigDecimal("30.00"),
          new BigDecimal("40.00"));

  @Test
  @DisplayName("Configuración propia selecciona los cuatro comportamientos")
  void should_select_each_behavior_when_amount_matches_its_configuration() {
    assertThat(BEHAVIOR.outcome(new BigDecimal("10.00"))).isEqualTo(CaptureOutcome.APPROVED);
    assertThat(BEHAVIOR.outcome(new BigDecimal("20.00"))).isEqualTo(CaptureOutcome.DECLINED);
    assertThat(BEHAVIOR.outcome(new BigDecimal("30.00"))).isEqualTo(CaptureOutcome.NO_RESPONSE);
    assertThat(BEHAVIOR.outcome(new BigDecimal("40.00")))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
    assertThat(BEHAVIOR.outcome(new BigDecimal("50.00"))).isEqualTo(CaptureOutcome.APPROVED);
  }

  @Test
  @DisplayName("La selección usa igualdad numérica y no la escala del importe")
  void should_compare_numerically_when_amount_scale_differs() {
    assertThat(BEHAVIOR.outcome(new BigDecimal("10.0000"))).isEqualTo(CaptureOutcome.APPROVED);
    assertThat(BEHAVIOR.outcome(new BigDecimal("20.0"))).isEqualTo(CaptureOutcome.DECLINED);
    assertThat(BEHAVIOR.outcome(new BigDecimal("3E+1"))).isEqualTo(CaptureOutcome.NO_RESPONSE);
    assertThat(BEHAVIOR.outcome(new BigDecimal("40.000")))
        .isEqualTo(CaptureOutcome.CAPTURED_NO_RESPONSE);
  }

  @Test
  @DisplayName("Una configuración inválida se rechaza")
  void should_reject_when_configuration_is_duplicated_or_outside_the_contract() {
    assertThatThrownBy(
            () ->
                new FakePaymentGatewayBehavior(
                    new BigDecimal("10.00"),
                    new BigDecimal("10.0"),
                    new BigDecimal("30.00"),
                    new BigDecimal("40.00")))
        .isInstanceOf(InvalidPaymentException.class);
    assertThatThrownBy(
            () ->
                new FakePaymentGatewayBehavior(
                    new BigDecimal("-1"),
                    new BigDecimal("20.00"),
                    new BigDecimal("30.00"),
                    new BigDecimal("40.00")))
        .isInstanceOf(InvalidPaymentException.class);
    assertThatThrownBy(
            () ->
                new FakePaymentGatewayBehavior(
                    new BigDecimal("10.00"),
                    new BigDecimal("20.00"),
                    new BigDecimal("30.00"),
                    Payment.MAX_TOTAL.add(BigDecimal.ONE)))
        .isInstanceOf(InvalidPaymentException.class);
  }
}
