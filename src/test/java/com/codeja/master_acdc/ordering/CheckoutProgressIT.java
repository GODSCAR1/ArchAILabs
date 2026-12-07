package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutProgressIT extends CheckoutHttpSupport {

  @Test
  @DisplayName("Compra completada conserva reserva cobro y confirmación")
  void should_record_ordered_history_when_stock_and_payment_succeed() throws Exception {
    UUID orderId = accepted(2);
    settleCheckout();
    assertThat(sagaState(orderId)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(available(product)).isEqualTo(8);

    sendReply(CheckoutKafka.paymentCaptured(orderId), orderId);
    settleCheckout();

    assertThat(sagaState(orderId)).isEqualTo("COMPLETED");
    assertThat(orderStatus(orderId)).isEqualTo("PAID");
    assertThat(durableHistory(orderId))
        .containsExactly(
            "order.placed.v1",
            "order.checkout-progressed.v1",
            "order.checkout-progressed.v1",
            "order.checkout-progressed.v1",
            "order.confirmed.v1");
    assertThat(steps(orderId))
        .containsExactly("CHECKOUT_STARTED", "STOCK_RESERVED", "PAYMENT_CAPTURED");
    assertThat(progressRows(orderId)).extracting(ProgressRow::sagaVersion).containsExactly(1, 2, 3);
    assertThat(events(orderId)).containsExactly("order.placed.v1", "order.confirmed.v1");
    assertThat(available(product)).as("el historial no reserva ni cobra por sí mismo").isEqualTo(8);
  }

  private List<String> steps(UUID orderId) {
    return progressRows(orderId).stream().map(ProgressRow::step).toList();
  }
}
