package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutInsufficientStockIT extends CheckoutSupport {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");

  @Test
  @DisplayName("Stock insuficiente termina el checkout")
  void should_reject_order_when_stock_is_insufficient() {
    Order order = pendingOrder(List.of(new OrderLine(A, 2)));
    stock(A, 1);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");

    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(sagaReason(saga)).isEqualTo("INSUFFICIENT_STOCK");
    assertThat(orderStatus(order.id())).isEqualTo("REJECTED");
    assertThat(available(A)).isEqualTo(1);
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isZero();
    assertThat(events(order.id())).containsExactly("order.rejected.v1");
  }

  @Test
  @DisplayName("Producto desconocido termina el checkout")
  void should_reject_order_when_product_is_unknown() {
    Order order = pendingOrder(List.of(new OrderLine(A, 2)));
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");

    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(sagaReason(saga)).isEqualTo("UNKNOWN_PRODUCT");
    assertThat(orderStatus(order.id())).isEqualTo("REJECTED");
    assertThat(
            jdbc.queryForObject(
                "select count(*) from stock where product_id = ?", Integer.class, A))
        .isZero();
    assertThat(commands(CheckoutKafka.PAYMENTS_COMMANDS, saga)).isZero();
  }

  @Test
  void should_keep_all_lines_when_one_line_is_unavailable() {
    Order order = pendingOrder(List.of(new OrderLine(A, 2), new OrderLine(B, 2)));
    stock(A, 10);
    stock(B, 1);
    UUID saga = UUID.randomUUID();
    start(saga, order, "25.30");

    settleCheckout();

    assertThat(sagaState(saga)).isEqualTo("FAILED");
    assertThat(available(A)).isEqualTo(10);
    assertThat(available(B)).isEqualTo(1);
    assertThat(orderStatus(order.id())).isEqualTo("REJECTED");
  }
}
