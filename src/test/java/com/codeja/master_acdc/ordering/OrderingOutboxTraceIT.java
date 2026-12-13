package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutStep;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OrderingOutboxTraceIT extends IntegrationTest {
  @Autowired private PublishOrderEvents orderEvents;
  @Autowired private PublishCheckoutEvents checkoutEvents;
  @Autowired private EnqueueCheckoutCommands commands;
  @Autowired private Tracer tracer;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_store_trace_context_when_event_progress_and_command_are_written() {
    UUID order = order();

    Span span = tracer.nextSpan().name("test-write").start();
    try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
      write(order);
    } finally {
      span.end();
    }

    String prefix = "00-" + span.context().traceId() + "-";
    assertThat(traceparents("outbox_event", order))
        .isNotEmpty()
        .allMatch(value -> value.startsWith(prefix));
    assertThat(traceparents("checkout_command_outbox", order))
        .isNotEmpty()
        .allMatch(value -> value.startsWith(prefix));
  }

  @Test
  @DisplayName("Contexto y mensaje se confirman juntos")
  void should_keep_nothing_publishable_when_context_and_message_roll_back() {
    UUID order = order();
    new TransactionTemplate(manager)
        .executeWithoutResult(
            status -> {
              Span span = tracer.nextSpan().name("test-rollback").start();
              try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
                write(order);
              } finally {
                span.end();
              }
              status.setRollbackOnly();
            });

    assertThat(count("outbox_event", order)).isZero();
    assertThat(count("checkout_command_outbox", order)).isZero();
  }

  @Test
  @DisplayName("Mensajes anteriores siguen publicándose")
  void should_store_null_context_when_there_is_no_span() {
    UUID order = order();

    write(order);

    assertThat(traceparents("outbox_event", order)).isNotEmpty().containsOnlyNulls();
    assertThat(traceparents("checkout_command_outbox", order)).isNotEmpty().containsOnlyNulls();
  }

  private void write(UUID order) {
    orderEvents.publish(
        List.of(new OrderPaymentStarted(order, 1, Instant.parse("2026-12-12T10:00:00Z"))));
    checkoutEvents.publish(
        List.of(
            new OrderCheckoutProgressed(
                UUID.randomUUID(),
                order,
                CheckoutStep.CHECKOUT_STARTED,
                new CheckoutProgress(
                    CheckoutState.RESERVING_STOCK,
                    Optional.empty(),
                    0,
                    CheckoutFailure.none(),
                    true),
                Instant.parse("2026-12-12T10:00:00Z"))),
        1);
    commands.enqueue(
        List.of(
            new CheckoutCommand.ReserveStock(
                UUID.nameUUIDFromBytes(
                    order.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                order,
                List.of(new OrderLine(UUID.randomUUID(), 1)))));
  }

  private UUID order() {
    UUID order = UUID.randomUUID();
    jdbc.update(
        "insert into orders (id, customer_id, status, version) values (?, ?, 'PENDING', 1)",
        order,
        UUID.randomUUID());
    jdbc.update(
        """
        insert into checkout_saga
        (id, order_id, lines, total, currency, policy, state, retries, payment_requested, version)
        values (?, ?, ?::jsonb, 10.00, 'EUR', '{}'::jsonb, 'RESERVING_STOCK', 0, true, 1)
        """,
        UUID.nameUUIDFromBytes(order.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
        order,
        """
        [{"productId":"%s","quantity":1}]
        """
            .formatted(UUID.randomUUID()));
    return order;
  }

  private List<String> traceparents(String table, UUID order) {
    if ("outbox_event".equals(table)) {
      return jdbc.queryForList(
          "select traceparent from outbox_event where aggregate_id = ?", String.class, order);
    }
    return jdbc.queryForList(
        """
        select command.traceparent from checkout_command_outbox command
        join checkout_saga saga on saga.id = command.saga_id
        where saga.order_id = ?
        """,
        String.class,
        order);
  }

  private long count(String table, UUID aggregate) {
    if ("outbox_event".equals(table)) {
      return jdbc.queryForObject(
          "select count(*) from outbox_event where aggregate_id = ?", Long.class, aggregate);
    }
    return jdbc.queryForObject(
        """
        select count(*) from checkout_command_outbox command
        join checkout_saga saga on saga.id = command.saga_id
        where saga.order_id = ?
        """,
        Long.class,
        aggregate);
  }
}
