package com.codeja.master_acdc.ordering.domain.checkout;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutRecordsValidationTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");

  @Test
  @DisplayName("Datos locales incompletos se rechazan")
  void should_reject_order_rejection_when_required_data_is_missing() {
    assertThatCode(() -> new OrderRejection(SAGA, CheckoutFailureReason.INSUFFICIENT_STOCK))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> new OrderRejection(null, CheckoutFailureReason.INSUFFICIENT_STOCK))
        .isInstanceOf(InvalidCheckoutException.class);
    assertThatThrownBy(() -> new OrderRejection(SAGA, null))
        .isInstanceOf(InvalidCheckoutException.class);
  }

  @Test
  @DisplayName("Datos locales incompletos se rechazan")
  void should_reject_compensation_stuck_when_required_data_is_missing() {
    assertThatCode(() -> new CompensationStuck(SAGA, ORDER, CompensationStep.RELEASE_STOCK, 3))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> new CompensationStuck(null, ORDER, CompensationStep.RELEASE_STOCK, 3))
        .isInstanceOf(InvalidCheckoutException.class);
    assertThatThrownBy(() -> new CompensationStuck(SAGA, null, CompensationStep.RELEASE_STOCK, 3))
        .isInstanceOf(InvalidCheckoutException.class);
    assertThatThrownBy(() -> new CompensationStuck(SAGA, ORDER, null, 3))
        .isInstanceOf(InvalidCheckoutException.class);
  }

  @Test
  @DisplayName("Datos locales incompletos se rechazan")
  void should_reject_invoice_retry_warning_when_required_data_is_missing() {
    assertThatCode(() -> new InvoiceRetryWarning(SAGA, ORDER)).doesNotThrowAnyException();
    assertThatThrownBy(() -> new InvoiceRetryWarning(null, ORDER))
        .isInstanceOf(InvalidCheckoutException.class);
    assertThatThrownBy(() -> new InvoiceRetryWarning(SAGA, null))
        .isInstanceOf(InvalidCheckoutException.class);
  }
}
