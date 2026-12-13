package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.event.OrderRejected;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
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
  private final TraceContext trace;

  public OrderEventsAdapter(
      ApplicationEventPublisher publisher, JdbcTemplate jdbc, TraceContext trace) {
    this.publisher = publisher;
    this.jdbc = jdbc;
    this.trace = trace;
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
          (aggregate_id, aggregate_version, event_type, payload, occurred_at, event_id, message,
           traceparent)
          values (?, ?, ?, cast(? as jsonb), ?, ?, cast(? as jsonb), ?)
          """,
          row.aggregateId(),
          row.version(),
          row.type(),
          row.payload(),
          Timestamp.from(row.occurredAt()),
          eventId,
          message == null ? null : JSON.writeValueAsString(message),
          trace.capture());
      switch (event) {
        case OrderCancelled cancelled -> publisher.publishEvent(cancelled);
        case OrderConfirmed ignored -> {}
        case OrderPlaced ignored -> {}
        case OrderPaymentStarted ignored -> {}
        case OrderPaymentAbandoned ignored -> {}
        case OrderRefunded ignored -> {}
        case OrderRejected ignored -> {}
      }
    }
  }
}
