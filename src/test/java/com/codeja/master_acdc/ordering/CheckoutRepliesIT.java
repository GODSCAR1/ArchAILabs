package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutRepliesIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Respuesta duplicada no repite efectos")
  void should_ignore_duplicate_when_payment_capture_is_repeated() {
    UUID saga = completed();

    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("COMPLETED");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
    assertThat(events(orderId(saga))).containsExactly("order.confirmed.v1");
  }

  @Test
  @DisplayName("Cobro tardío reitera anulación sin confirmar")
  void should_enqueue_refund_when_late_payment_arrives_after_failure() {
    UUID saga = failedByDeclinedPayment();

    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(orderStatus(orderId(saga))).isEqualTo("REJECTED");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga))
        .as("una captura y dos anulaciones tardías")
        .isEqualTo(3);
    assertThat(events(orderId(saga))).containsExactly("order.rejected.v1");
  }

  @Test
  @DisplayName("Reserva cancelada se traduce sin ampliar motivos")
  void should_translate_cancelled_reservation_when_stock_is_rejected() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");

    sendReply(CheckoutKafka.stockRejected(saga, "RESERVATION_CANCELLED"), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(sagaReason(saga)).isEqualTo("INVENTORY_TIMEOUT");
    assertThat(orderStatus(order.id())).isEqualTo("REJECTED");
  }

  @Test
  void should_ignore_duplicate_reservation_when_stock_was_already_reserved() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    settleCheckout();

    sendReply(CheckoutKafka.stockReserved(saga), saga);
    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
    assertThat(available(PRODUCT)).isEqualTo(8);
  }

  private UUID completed() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    settleCheckout();
    sendReply(CheckoutKafka.paymentCaptured(saga), saga);
    settleCheckout();
    return saga;
  }

  private UUID failedByDeclinedPayment() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    settleCheckout();
    sendReply(CheckoutKafka.paymentDeclined(saga), saga);
    settleCheckout();
    return saga;
  }

  private UUID orderId(UUID saga) {
    return jdbc.queryForObject("select order_id from checkout_saga where id = ?", UUID.class, saga);
  }
}
