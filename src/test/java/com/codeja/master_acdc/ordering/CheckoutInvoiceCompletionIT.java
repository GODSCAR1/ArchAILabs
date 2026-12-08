package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutInvoiceCompletionIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Factura emitida completa la compra durablemente")
  void should_complete_durably_when_invoice_is_issued() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    settleCheckout();

    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("COMPLETED");
    assertThat(orderStatus(order.id())).isEqualTo("PAID");
    assertThat(available(PRODUCT)).isEqualTo(8);
    assertThat(commandsOfType(saga, "CapturePayment")).isEqualTo(1);
    assertThat(commandsOfType(saga, "RefundPayment")).isZero();
    assertThat(commandsOfType(saga, "ReleaseStock")).isZero();
    assertThat(invoiceRows(saga))
        .singleElement()
        .satisfies(
            invoice -> {
              assertThat(invoice.get("order_id")).isEqualTo(order.id());
              assertThat((BigDecimal) invoice.get("total")).isEqualByComparingTo("25.30");
              assertThat(invoice.get("currency")).isEqualTo("EUR");
            });
    assertThat(events(order.id())).containsExactly("order.confirmed.v1");
    assertThat(steps(order.id()))
        .containsExactly(
            "CHECKOUT_STARTED",
            "STOCK_RESERVED",
            "PAYMENT_CAPTURED",
            "INVOICE_REQUESTED",
            "INVOICE_ISSUED");
  }

  private int commandsOfType(UUID saga, String type) {
    return jdbc.queryForObject(
        """
        select count(*) from checkout_command_outbox
        where saga_id = ? and message->>'type' = ?
        """,
        Integer.class,
        saga,
        type);
  }

  private List<String> steps(UUID orderId) {
    return progressRows(orderId).stream().map(ProgressRow::step).toList();
  }
}
