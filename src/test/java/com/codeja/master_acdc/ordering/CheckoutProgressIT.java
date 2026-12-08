package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutProgressIT extends CheckoutTimeoutSupport {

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
            "order.checkout-progressed.v2",
            "order.checkout-progressed.v2",
            "order.checkout-progressed.v2",
            "order.checkout-progressed.v2",
            "order.confirmed.v1",
            "order.checkout-progressed.v2");
    assertThat(steps(orderId))
        .containsExactly(
            "CHECKOUT_STARTED",
            "STOCK_RESERVED",
            "PAYMENT_CAPTURED",
            "INVOICE_REQUESTED",
            "INVOICE_ISSUED");
    assertThat(progressRows(orderId))
        .extracting(ProgressRow::sagaVersion)
        .containsExactly(1, 2, 3, 3, 4);
    assertThat(events(orderId)).containsExactly("order.placed.v1", "order.confirmed.v1");
    assertThat(available(product)).as("el historial no reserva ni cobra por sí mismo").isEqualTo(8);
  }

  @Test
  @DisplayName("Progreso v2 cubre solicitud aviso y emisión")
  void should_publish_invoice_milestones_when_invoice_is_requested_warned_and_issued()
      throws Exception {
    UUID sagaId = accepted(2);
    settleCheckout();
    assertThat(sagaState(sagaId)).isEqualTo("CAPTURING_PAYMENT");

    handleReply.handle(new CheckoutReply.PaymentCaptured(sagaId));
    assertThat(sagaState(sagaId)).isEqualTo("ISSUING_INVOICE");
    assertThat(steps(sagaId))
        .containsExactly(
            "CHECKOUT_STARTED", "STOCK_RESERVED", "PAYMENT_CAPTURED", "INVOICE_REQUESTED");

    for (int attempt = 0; attempt < 3; attempt++) {
      advanceToDeadline(sagaId);
      checkoutTimeoutJob.runOnce();
      assertThat(sagaState(sagaId)).isEqualTo("ISSUING_INVOICE");
    }

    handleReply.handle(new CheckoutReply.InvoiceIssued(sagaId));
    assertThat(sagaState(sagaId)).isEqualTo("COMPLETED");
    assertThat(steps(sagaId))
        .containsExactly(
            "CHECKOUT_STARTED",
            "STOCK_RESERVED",
            "PAYMENT_CAPTURED",
            "INVOICE_REQUESTED",
            "INVOICE_RETRY_WARNING",
            "INVOICE_ISSUED");
    assertThat(
            progressRows(sagaId).stream().filter(row -> "INVOICE_RETRY_WARNING".equals(row.step())))
        .singleElement()
        .satisfies(
            row -> assertThat(row.message().path("payload").path("retries").asInt()).isEqualTo(3));
    assertThat(steps(sagaId)).doesNotContain("COMPENSATION_RETRIED");
  }

  private List<String> steps(UUID orderId) {
    return progressRows(orderId).stream().map(ProgressRow::step).toList();
  }
}
