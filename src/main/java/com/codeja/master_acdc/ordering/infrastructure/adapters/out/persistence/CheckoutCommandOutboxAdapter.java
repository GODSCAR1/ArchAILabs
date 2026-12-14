package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Registra una fila durable por cada comando remoto en {@code checkout_command_outbox}. La
 * identidad del mensaje se genera una sola vez, al insertar, y nunca en el relay.
 */
public final class CheckoutCommandOutboxAdapter implements EnqueueCheckoutCommands {

  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final TraceContext trace;

  public CheckoutCommandOutboxAdapter(JdbcTemplate jdbc, Clock clock, TraceContext trace) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.trace = trace;
  }

  @Override
  public void enqueue(List<CheckoutCommand> commands) {
    for (CheckoutCommand command : commands) {
      enqueueOne(command);
    }
  }

  private void enqueueOne(CheckoutCommand command) {
    UUID eventId = UUID.randomUUID();
    Instant occurredAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
    CheckoutCommandMessage message =
        CheckoutCommandMessageMapper.toMessage(eventId, occurredAt, command);
    jdbc.update(
        """
        insert into checkout_command_outbox
        (saga_id, event_id, occurred_at, topic, message, traceparent)
        values (?, ?, ?, ?, cast(? as jsonb), ?)
        """,
        command.sagaId(),
        eventId,
        Timestamp.from(occurredAt),
        message.topic(),
        message.message(),
        trace.capture());
  }
}
