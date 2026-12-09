package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.port.CheckoutDetail;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutStartIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Test
  @DisplayName("Inicio durable solicita una reserva")
  void should_persist_and_request_reservation_when_starting() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();

    CheckoutDetail detail = start(saga, order, "25.30");

    assertThat(detail.progress().state()).isEqualTo(CheckoutState.RESERVING_STOCK);
    assertThat(sagaState(saga)).isEqualTo("RESERVING_STOCK");
    assertThat(sagaVersion(saga)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, saga)).isEqualTo(1);
    assertThat(available(PRODUCT)).as("el inicio no reserva en memoria").isEqualTo(10);

    settleCheckout();

    assertThat(available(PRODUCT)).isEqualTo(8);
    assertThat(sagaState(saga)).isEqualTo("CAPTURING_PAYMENT");
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isEqualTo(1);
  }

  @Test
  @DisplayName("Inicio repetido devuelve el progreso existente")
  void should_return_existing_progress_when_start_is_repeated() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");
    int version = sagaVersion(saga);

    CheckoutDetail repeated = start(saga, order, "25.3000");

    assertThat(repeated.progress().state()).isEqualTo(CheckoutState.RESERVING_STOCK);
    assertThat(sagaVersion(saga)).isEqualTo(version);
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, saga)).isEqualTo(1);
  }

  @Test
  @DisplayName("Inicio incompatible no altera la compra")
  void should_reject_incompatible_start_when_existing_data_differs() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    stock(PRODUCT, 10);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");

    assertThatThrownBy(() -> start(saga, order, "99.00"))
        .isInstanceOf(InvalidCheckoutException.class);

    assertThat(sagaState(saga)).isEqualTo("RESERVING_STOCK");
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, saga)).isEqualTo(1);
    assertThat(orderStatus(order.id())).isEqualTo("PENDING");
  }

  @Test
  void should_reject_start_when_order_is_not_pending() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    jdbc.update("update orders set status = 'PAID' where id = ?", order.id());
    UUID saga = UUID.randomUUID();

    assertThatThrownBy(() -> start(saga, order, "25.30"))
        .isInstanceOf(
            com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException.class);

    assertThat(sagaState(saga)).isNull();
    assertThat(commands(CheckoutKafka.INVENTORY_COMMANDS, saga)).isZero();
  }
}
