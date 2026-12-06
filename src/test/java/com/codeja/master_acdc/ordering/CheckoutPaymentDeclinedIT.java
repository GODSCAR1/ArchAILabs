package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutPaymentDeclinedIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Pago rechazado libera antes de rechazar")
  void should_release_stock_before_rejecting_when_payment_is_declined() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    settleCheckout();
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(available(PRODUCT)).isEqualTo(8);

    sendReply(CheckoutKafka.paymentDeclined(saga), saga);
    awaitProjectionConsumers();

    assertThat(sagaState(saga)).isEqualTo("RELEASING_STOCK");
    assertThat(orderStatus(order.id()))
        .as("aún no se rechaza antes de liberar")
        .isEqualTo("PENDING");
    assertThat(available(PRODUCT)).isEqualTo(8);

    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(sagaReason(saga)).isEqualTo("PAYMENT_DECLINED");
    assertThat(orderStatus(order.id())).isEqualTo("REJECTED");
    assertThat(available(PRODUCT)).as("vuelve al inicial, sin doble liberación").isEqualTo(10);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga))
        .as("sin anulación de cobro")
        .isEqualTo(1);
    assertThat(events(order.id())).containsExactly("order.rejected.v1");
  }
}
