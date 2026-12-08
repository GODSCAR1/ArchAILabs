package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class CheckoutCompletedIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  @DisplayName("Compra completada con Inventario real")
  void should_complete_order_when_stock_and_payment_succeed() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");

    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(available(PRODUCT)).isEqualTo(8);
    String capture = kafkaClient().commands(CheckoutKafka.PAYMENTS_COMMANDS, saga, 1).getFirst();
    assertThat(JSON.readTree(capture).path("payload").path("total").decimalValue())
        .isEqualByComparingTo("25.30");

    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("COMPLETED");
    assertThat(orderStatus(order.id())).isEqualTo("PAID");
    assertThat(available(PRODUCT)).as("no hay segunda reserva ni descuento").isEqualTo(8);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
    assertInvoice(saga, order.id());
    assertThat(steps(order.id()))
        .containsExactly(
            "CHECKOUT_STARTED",
            "STOCK_RESERVED",
            "PAYMENT_CAPTURED",
            "INVOICE_REQUESTED",
            "INVOICE_ISSUED");
    assertThat(events(order.id())).containsExactly("order.confirmed.v1");
    JsonNode confirmed = JSON.readTree(confirmationMessage(order.id()));
    assertThat(confirmed.path("payload").path("fromStatus").asText()).isEqualTo("PENDING");
    assertThat(confirmed.path("payload").path("toStatus").asText()).isEqualTo("PAID");
    assertThat(confirmed.path("payload").path("fixedAmount").decimalValue())
        .isEqualByComparingTo("25.30");
  }

  private void assertInvoice(UUID saga, UUID orderId) {
    assertThat(commands(CheckoutKafka.BILLING_COMMANDS, saga)).isEqualTo(1);
    assertThat(invoiceRows(saga))
        .singleElement()
        .satisfies(
            invoice -> {
              assertThat(invoice.get("order_id")).isEqualTo(orderId);
              assertThat((BigDecimal) invoice.get("total")).isEqualByComparingTo("25.30");
              assertThat(invoice.get("currency")).isEqualTo("EUR");
            });
  }

  private List<String> steps(UUID orderId) {
    return progressRows(orderId).stream().map(ProgressRow::step).toList();
  }

  private String confirmationMessage(UUID orderId) {
    return jdbc.queryForObject(
        """
        select message::text from outbox_event
        where aggregate_id = ? and event_type = 'order.confirmed.v1'
        """,
        String.class,
        orderId);
  }
}
