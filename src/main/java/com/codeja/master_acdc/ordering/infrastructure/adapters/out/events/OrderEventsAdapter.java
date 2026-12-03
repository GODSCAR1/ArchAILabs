package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

public final class OrderEventsAdapter implements PublishOrderEvents {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final ApplicationEventPublisher publisher;
  private final JdbcTemplate jdbc;

  public OrderEventsAdapter(ApplicationEventPublisher publisher, JdbcTemplate jdbc) {
    this.publisher = publisher;
    this.jdbc = jdbc;
  }

  @Override
  public void publish(List<OrderEvent> events) {
    for (OrderEvent event : events) {
      var row = OrderEventMapper.toRow(event);
      UUID eventId = UUID.randomUUID();
      @Nullable ObjectNode message = OrderIntegrationEventMapper.message(event, eventId);
      jdbc.update(
          """
          insert into outbox_event
          (aggregate_id, aggregate_version, event_type, payload, occurred_at, event_id, message)
          values (?, ?, ?, cast(? as jsonb), ?, ?, cast(? as jsonb))
          """,
          row.aggregateId(),
          row.version(),
          row.type(),
          row.payload(),
          Timestamp.from(row.occurredAt()),
          eventId,
          message == null ? null : JSON.writeValueAsString(message));
      switch (event) {
        case OrderCancelled cancelled -> publisher.publishEvent(cancelled);
        case OrderConfirmed confirmed -> append(confirmed);
        case OrderPlaced ignored -> {}
        case OrderPaymentStarted ignored -> {}
        case OrderPaymentAbandoned ignored -> {}
        case OrderRefunded ignored -> {}
      }
    }
  }

  private void append(OrderConfirmed event) {
    UUID[] ids = event.lines().stream().map(OrderLine::productId).toArray(UUID[]::new);
    jdbc.update(
        """
        insert into order_confirmation_outbox (id, order_id, product_ids) values (?, ?, ?)
        """,
        statement -> {
          statement.setObject(1, UUID.randomUUID());
          statement.setObject(2, event.orderId());
          statement.setArray(3, statement.getConnection().createArrayOf("uuid", ids));
        });
  }
}
