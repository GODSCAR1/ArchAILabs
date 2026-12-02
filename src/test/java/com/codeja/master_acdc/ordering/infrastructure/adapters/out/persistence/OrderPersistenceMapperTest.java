package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderPersistenceMapperTest {
  @Test
  void should_preserve_identity_status_and_lines_when_round_tripping_order() {
    var order =
        Order.restore(
            UUID.randomUUID(),
            UUID.randomUUID(),
            OrderStatus.CANCELLED,
            List.of(new OrderLine(UUID.randomUUID(), 3)),
            7);
    var restored = OrderPersistenceMapper.toDomain(OrderPersistenceMapper.toEntity(order));
    assertThat(restored).isEqualTo(order);
    assertThat(restored.customerId()).isEqualTo(order.customerId());
    assertThat(restored.status()).isEqualTo(order.status());
    assertThat(restored.lines()).isEqualTo(order.lines());
    assertThat(restored.version()).isEqualTo(7);
    assertThat(restored.pullEvents()).isEmpty();
  }
}
