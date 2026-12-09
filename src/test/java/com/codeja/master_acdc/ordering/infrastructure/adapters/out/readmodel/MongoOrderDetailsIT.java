package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.OrderProjectionTestSupport;
import com.codeja.master_acdc.ordering.application.port.OrderDetailsQuery;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class MongoOrderDetailsIT extends OrderProjectionTestSupport {
  @Autowired private OrderDetailsQuery query;

  @Test
  void should_filter_ownership_and_snapshot_when_reading_detail() {
    seedPlaced();
    awaitOrderProjections();
    var own = query.findVisibleById(id, new OrderReadScope.Own(customer)).orElseThrow();
    assertThat(own.lines())
        .singleElement()
        .satisfies(
            line -> {
              assertThat(line.productId()).isEqualTo(product);
              assertThat(line.productName()).isEqualTo("Producto");
              assertThat(line.quantity()).isEqualTo(3);
            });
    assertThat(own.metadata().catalogAvailable()).isTrue();
    assertThat(query.findVisibleById(id, OrderReadScope.Global.INSTANCE)).contains(own);
    assertThat(query.findVisibleById(id, OrderReadScope.None.INSTANCE)).isEmpty();
    assertThat(query.findVisibleById(id, new OrderReadScope.Own(java.util.UUID.randomUUID())))
        .isEmpty();
    assertThat(query.findOwner(id)).contains(customer);
  }

  @Test
  void should_hide_skeleton_when_only_transition_has_arrived() {
    transition("order.confirmed.v1", 3, "PAYING", "PAID");
    awaitOrderProjections();
    assertThat(query.findVisibleById(id, OrderReadScope.Global.INSTANCE)).isEmpty();
    assertThat(query.findOwner(id)).isEmpty();
  }
}
