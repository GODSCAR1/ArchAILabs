package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionProcessor;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;

public final class OrderProjectionProcessorAdapter implements OrderProjectionProcessor {
  private final JdbcTemplate jdbc;
  private final Consumer<OrderProjectionEvent> projector;
  private final Clock clock;
  private final String name;
  private final int batchSize;

  public OrderProjectionProcessorAdapter(
      JdbcTemplate jdbc,
      Consumer<OrderProjectionEvent> projector,
      Clock clock,
      String name,
      int batchSize) {
    if (name.isBlank() || batchSize < 1) {
      throw new IllegalArgumentException("Invalid projection configuration");
    }
    this.jdbc = jdbc;
    this.projector = projector;
    this.clock = clock;
    this.name = name;
    this.batchSize = batchSize;
  }

  @Override
  public void process() {
    List<Long> checkpoints =
        jdbc.queryForList(
            """
            select last_event_id from projection_checkpoint
            where projection_name = ? for update skip locked
            """,
            Long.class,
            name);
    if (checkpoints.isEmpty()) {
      return;
    }
    for (var row : eventsAfter(checkpoints.getFirst())) {
      if (!row.eligible()) {
        break;
      }
      apply(row);
      jdbc.update(
          """
          update projection_checkpoint set last_event_id = ? where projection_name = ?
          """,
          row.id(),
          name);
    }
  }

  private List<OrderProjectionEnvelope> eventsAfter(long lastId) {
    return jdbc.query(
        """
        select id, aggregate_id, aggregate_version, event_type, payload::text, occurred_at,
        created_at < now() - interval '2 seconds' as eligible
        from outbox_event where id > ? order by id limit ?
        """,
        (row, index) ->
            new OrderProjectionEnvelope(
                row.getLong("id"),
                row.getObject("aggregate_id", UUID.class),
                row.getInt("aggregate_version"),
                row.getString("event_type"),
                row.getString("payload"),
                row.getTimestamp("occurred_at").toInstant(),
                row.getBoolean("eligible")),
        lastId,
        batchSize);
  }

  private void apply(OrderProjectionEnvelope row) {
    OrderProjectionEvent payload;
    try {
      payload = OrderProjectionPayloadMapper.fromEnvelope(row);
    } catch (IllegalArgumentException invalidPayload) {
      recordFailure(row.id(), "invalid-event-payload");
      return;
    }
    try {
      projector.accept(payload);
    } catch (OrderProjectionRejectedException rejected) {
      recordFailure(row.id(), rejected.code());
    }
  }

  private void recordFailure(long eventId, String error) {
    jdbc.update(
        """
        insert into projection_failure (event_id, projection_name, error, failed_at)
        values (?, ?, ?, ?)
        on conflict (event_id, projection_name) do nothing
        """,
        eventId,
        name,
        error,
        Timestamp.from(clock.instant()));
  }
}
