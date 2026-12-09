package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BillingCheckoutIsolationIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Compra real solicita y emite la factura")
  void should_request_and_issue_invoice_when_real_checkout_completes() {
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
    assertThat(commands(CheckoutKafka.BILLING_COMMANDS, saga)).isEqualTo(1);
    assertThat(invoiceRows(saga))
        .singleElement()
        .satisfies(
            invoice -> {
              assertThat(invoice.get("order_id")).isEqualTo(order.id());
              assertThat((BigDecimal) invoice.get("total")).isEqualByComparingTo("25.30");
              assertThat(invoice.get("currency")).isEqualTo("EUR");
            });
    assertThat(billingReplies()).isEqualTo(1);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, saga)).isEqualTo(1);
    assertThat(progressTypes(order.id())).isNotEmpty().containsOnly("order.checkout-progressed.v2");
  }

  private int billingReplies() {
    return jdbc.queryForObject("select count(*) from billing_checkout_outbox", Integer.class);
  }

  private List<String> progressTypes(UUID orderId) {
    return jdbc.queryForList(
        """
        select event_type from outbox_event
        where aggregate_id = ? and event_type like 'order.checkout-progressed.%'
        """,
        String.class, orderId);
  }
}
