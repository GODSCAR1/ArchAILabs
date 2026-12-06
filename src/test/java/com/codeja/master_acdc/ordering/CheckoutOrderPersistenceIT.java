package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class CheckoutOrderPersistenceIT extends CheckoutSupport {
  private static final UUID PRODUCT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Confirmación condicional conserva líneas")
  void should_confirm_without_replacing_lines_when_version_matches() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));

    write(() -> spiedOrders.confirmCheckoutIfPending(order.id(), 2));

    assertThat(orderStatus(order.id())).isEqualTo("PAID");
    assertThat(orderVersion(order.id())).isEqualTo(2);
    assertThat(lines(order.id())).containsExactly(new OrderLine(PRODUCT, 2));
  }

  @Test
  void should_reject_stale_transition_when_version_does_not_match() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));
    write(() -> spiedOrders.confirmCheckoutIfPending(order.id(), 2));

    assertThatThrownBy(() -> write(() -> spiedOrders.confirmCheckoutIfPending(order.id(), 2)))
        .isInstanceOf(ObjectOptimisticLockingFailureException.class);

    assertThat(orderStatus(order.id())).isEqualTo("PAID");
    assertThat(orderVersion(order.id())).isEqualTo(2);
    assertThat(lines(order.id())).containsExactly(new OrderLine(PRODUCT, 2));
  }

  @Test
  void should_reject_order_without_replacing_lines_when_pending() {
    Order order = pendingOrder(List.of(new OrderLine(PRODUCT, 2)));

    write(() -> spiedOrders.rejectIfPending(order.id(), 2));

    assertThat(orderStatus(order.id())).isEqualTo("REJECTED");
    assertThat(orderVersion(order.id())).isEqualTo(2);
    assertThat(lines(order.id())).containsExactly(new OrderLine(PRODUCT, 2));
  }

  private int orderVersion(UUID orderId) {
    return jdbc.queryForObject("select version from orders where id = ?", Integer.class, orderId);
  }

  private void write(Runnable action) {
    new TransactionTemplate(manager).executeWithoutResult(status -> action.run());
  }

  private List<OrderLine> lines(UUID orderId) {
    return jdbc.query(
        "select product_id, quantity from order_lines where order_id = ? order by product_id",
        (row, index) ->
            new OrderLine(row.getObject("product_id", UUID.class), row.getInt("quantity")),
        orderId);
  }
}
