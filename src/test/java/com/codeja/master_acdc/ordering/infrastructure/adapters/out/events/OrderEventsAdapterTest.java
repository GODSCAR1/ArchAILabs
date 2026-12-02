package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static com.codeja.master_acdc.ordering.OrderFixtures.CREATION;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;

class OrderEventsAdapterTest {
  private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final OrderEventsAdapter adapter = new OrderEventsAdapter(publisher, jdbc);

  @Test
  @DisplayName("La cancelación se envía al publicador de Spring")
  void should_publish_spring_event_when_order_is_cancelled() {
    var event = new OrderCancelled(UUID.randomUUID(), List.of(), 2, NOW, OrderStatus.PENDING);
    adapter.publish(List.of(event));
    verify(publisher).publishEvent(event);
    verify(jdbc).update(contains("insert into outbox_event"), any(Object[].class));
  }

  @Test
  @DisplayName("La confirmación se escribe en el outbox")
  void should_write_outbox_when_order_is_confirmed() {
    var event = new OrderConfirmed(UUID.randomUUID(), List.of(UUID.randomUUID()), 3, NOW);
    adapter.publish(List.of(event));
    verify(jdbc).update(contains("order_confirmation_outbox"), any(PreparedStatementSetter.class));
    verifyNoInteractions(publisher);
  }

  @Test
  void should_append_every_event_when_all_payment_transitions_are_published() {
    var order =
        Order.place(UUID.randomUUID(), List.of(new OrderLine(UUID.randomUUID(), 1)), CREATION);
    order.confirm(NOW);
    order.abandonPayment(NOW);
    order.confirm(NOW);
    order.registerPayment(NOW);
    order.refund(NOW);
    adapter.publish(order.pullEvents());
    verify(jdbc, times(6)).update(contains("insert into outbox_event"), any(Object[].class));
    verify(jdbc).update(contains("order_confirmation_outbox"), any(PreparedStatementSetter.class));
    verifyNoInteractions(publisher);
  }
}
